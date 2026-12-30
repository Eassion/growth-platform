package io.growth.infrastructure.messaging;

import io.growth.infrastructure.datasource.Shards;
import io.growth.shared.event.Event;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;

@Component
public class OutboxWorker {
    private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
    private static final int BATCH = 100;
    private static final long LEASE_MS = 10_000;
    private static final long[] BACKOFF = {10_000, 30_000, 60_000, 300_000, 900_000};
    private record Attempt(Event event, int number, long lease) {}

    private final Shards shards;
    private final Event.Publisher sender;

    public OutboxWorker(Shards shards, Event.Publisher sender) {
        this.shards = shards;
        this.sender = sender;
    }

    // The after-commit listener already has the payload. Only the first claimant may send it.
    void publishOne(Event event) {
        JdbcTemplate sql = shards.sql(Shards.locate(event.user()).db());
        long lease = System.currentTimeMillis() + LEASE_MS;
        int claimed = sql.update("""
                update outbox set status='SENDING', attempts=attempts+1, retry_at=?
                where event_id=? and status='INIT' and attempts=0
                """, lease, event.id());
        if (claimed == 1) send(sql, List.of(new Attempt(event, 1, lease)));
    }

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void publish() {
        for (int db = 1; db <= 2; db++) {
            try {
                JdbcTemplate sql = shards.sql(db);
                for (int i = 0; i < 4; i++) {
                    List<Attempt> batch = transaction(sql).execute(s -> claimBatch(sql));
                    send(sql, batch);
                    if (batch.size() < BATCH) break;
                }
            } catch (RuntimeException error) {
                log.error("Outbox poll failed on shard {}", db, error);
            }
        }
    }

    static TransactionTemplate transaction(JdbcTemplate sql) {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(sql.getDataSource()));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    // Both paths release database locks before waiting for broker confirmations.
    private void send(JdbcTemplate sql, List<Attempt> batch) {
        var pending = new LinkedHashMap<Attempt, CompletableFuture<Boolean>>();
        for (Attempt attempt : batch) {
            try {
                pending.put(attempt, sender.send(attempt.event()).orTimeout(4, TimeUnit.SECONDS));
            } catch (Exception error) {
                pending.put(attempt, CompletableFuture.failedFuture(error));
            }
        }
        pending.forEach((attempt, result) -> {
            String failure = null;
            try {
                if (!Boolean.TRUE.equals(result.join())) failure = "NACK_OR_RETURNED";
            } catch (CompletionException | CancellationException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                failure = "SEND_" + cause.getClass().getSimpleName();
                log.warn("Delivery failed for {}: {}", attempt.event().id(), cause.toString());
            }
            complete(sql, attempt, failure);
        });
    }

    private List<Attempt> claimBatch(JdbcTemplate sql) {
        long now = System.currentTimeMillis();
        // An expired SENDING lease recovers a dead worker. An expired SENT row has no
        // business receipt: the consumer commits the receipt and CONSUMED together.
        var rows = sql.query("""
                select * from outbox where status in ('INIT','SENDING','SENT') and retry_at<=?
                order by retry_at,event_id limit ? for update skip locked
                """, (r, i) -> new Attempt(EventRowMapper.read(r, i), r.getInt("attempts") + 1, now + LEASE_MS),
                now, BATCH);
        var claimed = new ArrayList<Attempt>();
        for (Attempt row : rows) {
            String key = row.event().id();
            if (row.number() > BACKOFF.length + 1) {
                sql.update("update outbox set status='FAILED',last_error='RECEIPT_TIMEOUT' where event_id=?", key);
                log.error("Outbox isolated after missing receipt: {}", key);
                continue;
            }
            sql.update("update outbox set status='SENDING',attempts=?,retry_at=? where event_id=?",
                    row.number(), row.lease(), key);
            claimed.add(row);
        }
        return claimed;
    }

    private void complete(JdbcTemplate sql, Attempt attempt, String failure) {
        boolean failed = failure != null && attempt.number() > BACKOFF.length;
        String state = failure == null ? "SENT" : failed ? "FAILED" : "INIT";
        long now = System.currentTimeMillis();
        long retry = failure == null ? now + 60_000 : failed ? 0 : now + BACKOFF[attempt.number() - 1];
        // A fast consumer or a newer lease may already have advanced this row.
        int changed = sql.update("""
                update outbox set status=?, retry_at=?, last_error=?
                where event_id=? and status='SENDING' and attempts=? and retry_at=?
                """, state, retry, failure, attempt.event().id(), attempt.number(), attempt.lease());
        if (failed && changed == 1) log.error("Outbox isolated: {} {}", attempt.event().id(), failure);
    }
}
