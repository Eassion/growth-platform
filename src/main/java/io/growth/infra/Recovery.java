package io.growth.infra;

import io.growth.activity.DrawService;
import io.growth.application.Event;
import io.growth.domain.DrawTemplate.Request;

import java.util.*;
import java.util.concurrent.*;

import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Recovery {
    private static final Logger log = LoggerFactory.getLogger(Recovery.class);
    private final Shards shards;
    private final Event.Publisher sender;
    private final DrawService draws;

    public Recovery(Shards shards, Event.Publisher sender, DrawService draws) {
        this.shards = shards;
        this.sender = sender;
        this.draws = draws;
    }

    private static final int BATCH = 100;
    private static final int MAX_BATCHES = 4;

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void publish() {
        for (int db = 1; db <= 2; db++) {
            JdbcTemplate sql = shards.sql(db);
            for (int i = 0; i < MAX_BATCHES; i++) {
                long lease = System.currentTimeMillis() + 10_000;
                List<Event> events = claim(sql, lease);
                if (events.isEmpty()) break;
                List<String> confirmed = send(events);
                if (!confirmed.isEmpty()) {
                    new NamedParameterJdbcTemplate(sql).update("""
                            update outbox set sent=true,retry_at=:check
                            where event_id in (:ids) and sent=false and retry_at=:lease
                            """, Map.of("check", System.currentTimeMillis()+60_000,
                                    "ids", confirmed, "lease", lease));
                }
                if (events.size() < BATCH || confirmed.size() != events.size()) break;
            }
        }
    }

    // Hold row locks only while leasing. Other instances skip the locked batch.
    private List<Event> claim(JdbcTemplate sql, long lease) {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(sql.getDataSource()));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx.execute(status -> {
            var events = sql.query("""
                    select * from outbox where sent=false and retry_at<=?
                    order by retry_at,event_id limit ? for update skip locked
                    """, Event::read, System.currentTimeMillis(), BATCH);
            if (!events.isEmpty()) {
                new NamedParameterJdbcTemplate(sql).update("""
                        update outbox set attempts=attempts+1,retry_at=:lease where event_id in (:ids)
                        """, Map.of("lease", lease, "ids", events.stream().map(Event::id).toList()));
            }
            return events;
        });
    }

    // Send first, then collect independent confirmations under a bounded deadline.
    private List<String> send(List<Event> events) {
        Map<String, CompletableFuture<Boolean>> pending = new LinkedHashMap<>();
        for (Event event : events) {
            try {
                pending.put(event.id(), sender.send(event).orTimeout(4, TimeUnit.SECONDS));
            } catch (Exception error) {
                log.warn("publish failed, lease will expire for {}", event.id(), error);
                break;
            }
        }
        List<String> confirmed = new ArrayList<>();
        pending.forEach((id, ack) -> {
            try {
                if (ack.join()) confirmed.add(id);
                else log.warn("unroutable or rejected message {}", id);
            } catch (CompletionException | CancellationException error) {
                log.warn("missing publisher confirmation {}", id, error);
            }
        });
        return confirmed;
    }

    /** Publisher confirms only prove broker acceptance. Redrive missing business receipts. */
    @Scheduled(fixedDelay = 30000)
    public void reconcile() {
        for (int db = 1; db <= 2; db++) {
            var sql = shards.sql(db);
            sql.update(
                    """
                    update outbox set sent=false where sent=true and retry_at<=?
                    and not exists (select 1 from ledger where ledger.event_id=outbox.event_id)
                    and not exists (select 1 from award_record r
                                    where r.event_id=outbox.event_id and r.status<>'PENDING')
                    """,
                    System.currentTimeMillis());
        }
    }

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void resume() {
        for (int db = 1; db <= 2; db++)
            for (int t = 0; t < 4; t++) {
                String table = "draw_order" + new Shards.Route(db, t).suffix();
                var requests =
                        shards.sql(db)
                                .query(
                                        "select user_id,activity_id,request_id from "
                                                + table
                                                + " where result_id is null and created_at<? order"
                                                + " by created_at limit 50",
                                        (r, n) ->
                                                new Request(
                                                        r.getString(1),
                                                        r.getLong(2),
                                                        r.getString(3)),
                                        System.currentTimeMillis() - 5000);
                for (Request request : requests) {
                    try {
                        draws.draw(request);
                    } catch (Exception ex) {
                        log.error("pending order {}", request, ex);
                    }
                }
            }
    }
}
