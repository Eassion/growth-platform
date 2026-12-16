package io.growth.infra;

import io.growth.application.Accounts.Award;
import io.growth.application.Event;
import io.growth.domain.Reward.Type;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;

import static io.growth.domain.Failure.require;

/** Invoked inside the consumer's user-shard transaction, with the outbox row locked. */
@Component
public class AwardDispatcher {
    @FunctionalInterface
    private interface Handler {
        String grant(Event event, long value);
    }

    private final JdbcTemplate sql;
    private final Map<Type, Handler> handlers;

    public AwardDispatcher(JdbcTemplate sql) {
        this.sql = sql;
        handlers = Map.of(
                Type.CREDIT, (e, v) -> asset(e, Math.toIntExact(v), 0),
                Type.TICKET, (e, v) -> asset(e, 0, Math.toIntExact(v)),
                Type.MEMBER, this::extendMembership,
                // The order is the unique local coupon instance or fulfillment reference.
                Type.COUPON, (e, v) -> "ISSUED",
                Type.PHYSICAL, (e, v) -> "AWAITING_SHIPMENT");
    }

    private static final String COLUMNS =
            "select order_id,prize_id,title,award_type,award_value,status from award_record ";

    Award find(String user, long activity, String order) {
        return sql.query(COLUMNS + "where user_id=? and activity_id=? and order_id=?",
                r -> r.next() ? new Award(r.getString(1), r.getLong(2), r.getString(3),
                        Type.valueOf(r.getString(4)), r.getLong(5), r.getString(6)) : null,
                user, activity, order);
    }

    void dispatch(Event event) {
        var award = sql.queryForObject(COLUMNS + "where event_id=? and user_id=? and activity_id=? for update",
                (r, i) -> new Award(r.getString(1), r.getLong(2), r.getString(3),
                        Type.valueOf(r.getString(4)), r.getLong(5), r.getString(6)),
                event.id(), event.user(), event.activity());
        if (!award.status().equals("PENDING")) return;
        String status = handlers.get(award.type()).grant(event, award.value());
        require(sql.update("""
                update award_record set status=?,processed_at=CURRENT_TIMESTAMP
                where event_id=? and status='PENDING'
                """, status, event.id()) == 1, "AWARD_CONFLICT");
    }

    private String extendMembership(Event event, long days) {
        sql.update("insert into membership values(?,0) on duplicate key update user_id=user_id", event.user());
        sql.update("update membership set expires_ms=greatest(expires_ms,?)+? where user_id=?",
                System.currentTimeMillis(), Duration.ofDays(days).toMillis(), event.user());
        return "ISSUED";
    }

    String asset(Event event, int points, int tickets) {
        sql.update("insert into ledger values(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                event.id(), event.user(), event.activity(), event.kind(), points, tickets);
        int rows = tickets > 0
                ? sql.update("update account set tickets=tickets+? where user_id=? and activity_id=?",
                        tickets, event.user(), event.activity())
                : sql.update("update wallet set points=points+? where user_id=?", points, event.user());
        require(rows == 1, "ACCOUNT_MISSING");
        return "ISSUED";
    }
}
