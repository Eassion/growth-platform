package io.growth.infra;

import io.growth.activity.Accounts.Award;
import io.growth.wallet.PointsWallet;
import io.growth.application.Event;
import io.growth.domain.Reward.Type;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.sql.ResultSet;
import java.sql.SQLException;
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

    public AwardDispatcher(JdbcTemplate sql, PointsWallet wallets) {
        this.sql = sql;
        handlers = Map.of(
                Type.CREDIT, (e, v) -> {
                    wallets.credit(e, Math.toIntExact(v));
                    return "ISSUED";
                },
                Type.TICKET, (e, v) -> tickets(e, Math.toIntExact(v)),
                Type.MEMBER, this::extendMembership,
                // The order is the unique local coupon instance or fulfillment reference.
                Type.COUPON, (e, v) -> "ISSUED",
                Type.PHYSICAL, (e, v) -> "AWAITING_SHIPMENT");
    }

    static Award readAward(ResultSet r) throws SQLException {
        return new Award(r.getString("order_id"), r.getLong("prize_id"), r.getString("title"),
                Type.valueOf(r.getString("award_type")), r.getLong("award_value"), r.getString("status"));
    }

    Award find(String user, long activity, String order) {
        return sql.query("select * from award_record where user_id=? and activity_id=? and order_id=?",
                r -> r.next() ? readAward(r) : null,
                user, activity, order);
    }

    void dispatch(Event event) {
        var award = sql.queryForObject(
                "select * from award_record where event_id=? and user_id=? and activity_id=? for update",
                (r, i) -> readAward(r),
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

    String tickets(Event event, int tickets) {
        sql.update("insert into ledger values(?,?,?,?,0,?,CURRENT_TIMESTAMP)",
                event.id(), event.user(), event.activity(), event.kind(), tickets);
        require(sql.update("update account set tickets=tickets+? where user_id=? and activity_id=?",
                tickets, event.user(), event.activity()) == 1, "ACCOUNT_MISSING");
        return "ISSUED";
    }
}
