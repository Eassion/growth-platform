package io.growth.infra;

import io.growth.application.Event;
import io.growth.domain.Failure;
import io.growth.wallet.PointsWallet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import static io.growth.domain.Failure.require;

@Service
public class EventLog implements Event.Outbox {
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final AwardDispatcher dispatcher;
    private final PointsWallet wallets;

    public EventLog(JdbcTemplate sql, TransactionTemplate tx, AwardDispatcher dispatcher,
                    PointsWallet wallets) {
        this.sql = sql;
        this.tx = tx;
        this.dispatcher = dispatcher;
        this.wallets = wallets;
    }

    public void enqueue(Event event) {
        sql.update(
                "insert into outbox values(?,?,?,?,?,false,0,0)",
                event.id(),
                event.user(),
                event.activity(),
                event.kind(),
                event.amount());
    }

    @Routed
    public void consume(String user, Event event) {
        tx.executeWithoutResult(
                s -> {
                    // Lock the event, not every account belonging to the same user.
                    Event saved =
                            sql.queryForObject(
                                    "select * from outbox where event_id=? for update",
                                    Event::read,
                                    event.id());
                    require(event.equals(saved) && event.user().equals(user), "INVALID_EVENT");
                    // Includes credit receipts created before award_record was introduced.
                    if (sql.queryForObject("select count(*) from ledger where event_id=?",
                            Integer.class, event.id()) > 0) return;
                    switch (event.kind()) {
                        case "AWARD" -> dispatcher.dispatch(event);
                        case "REBATE" -> wallets.credit(event, event.amount());
                        case "QUOTA" -> dispatcher.tickets(event, event.amount());
                        default -> throw new Failure("UNKNOWN_EVENT");
                    }
                    sql.update("update outbox set sent=true,retry_at=? where event_id=?",
                            Long.MAX_VALUE, event.id());
                });
    }
}
