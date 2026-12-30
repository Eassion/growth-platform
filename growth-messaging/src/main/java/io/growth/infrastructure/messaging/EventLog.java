package io.growth.infrastructure.messaging;

import static io.growth.shared.exception.Failure.require;

import io.growth.award.application.AwardDispatcher;
import io.growth.infrastructure.datasource.Routed;
import io.growth.shared.event.Event;
import io.growth.shared.exception.Failure;
import io.growth.wallet.application.PointsWallet;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EventLog implements Event.Outbox {
    private record Saved(Event event, String status) {}

    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final AwardDispatcher dispatcher;
    private final PointsWallet wallets;
    private final ApplicationEventPublisher notifications;

    public EventLog(JdbcTemplate sql, TransactionTemplate tx, AwardDispatcher dispatcher,
                    PointsWallet wallets, ApplicationEventPublisher notifications) {
        this.sql = sql;
        this.tx = tx;
        this.dispatcher = dispatcher;
        this.wallets = wallets;
        this.notifications = notifications;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(Event event) {
        sql.update("insert into outbox(event_id,user_id,activity_id,kind,amount,retry_at) values(?,?,?,?,?,?)",
                event.id(), event.user(), event.activity(), event.kind(), event.amount(), System.currentTimeMillis());
        notifications.publishEvent(event);
    }

    @Routed
    public void consume(String user, Event event) {
        tx.executeWithoutResult(s -> {
            var rows = sql.query("select * from outbox where event_id=? for update",
                    (r, i) -> new Saved(EventRowMapper.read(r, i), r.getString("status")), event.id());
            if (rows.isEmpty()) {
                // A delayed duplicate may arrive after the atomic move to the archive.
                var archived = sql.query("select * from outbox_archive where event_id=?",
                        EventRowMapper::read, event.id());
                require(archived.contains(event) && event.user().equals(user), "INVALID_EVENT");
                return;
            }
            Saved saved = rows.get(0);
            require(event.equals(saved.event()) && event.user().equals(user), "INVALID_EVENT");
            if ("CONSUMED".equals(saved.status()) || "FAILED".equals(saved.status())) return;

            // Older deployments can have receipts for work already completed before migration.
            if (sql.queryForObject("select count(*) from ledger where event_id=?", Integer.class, event.id()) == 0) {
                switch (event.kind()) {
                    case "AWARD" -> dispatcher.dispatch(event);
                    case "REBATE" -> wallets.credit(event, event.amount());
                    case "QUOTA" -> dispatcher.tickets(event, event.amount());
                    default -> throw new Failure("UNKNOWN_EVENT");
                }
            }
            sql.update("""
                    update outbox set status='CONSUMED', consumed_at=CURRENT_TIMESTAMP,
                    retry_at=0, last_error=null where event_id=?
                    """, event.id());
        });
    }
}
