package io.growth.wallet;

import io.growth.application.Event;
import io.growth.infra.Routed;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static io.growth.domain.Failure.require;

@Service
public class PointsWallet {
    public record State(boolean blocked, long points) {}

    private final JdbcTemplate sql;

    public PointsWallet(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Routed
    public long balance(String user) {
        return sql.query("select points from wallet where user_id=?",
                r -> r.next() ? r.getLong(1) : 0L, user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public State openAndLock(String user) {
        sql.update("insert into wallet values(?,0,false) on duplicate key update user_id=user_id", user);
        return lock(user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public State lock(String user) {
        return sql.query("select blocked,points from wallet where user_id=? for update",
                r -> r.next() ? new State(r.getBoolean(1), r.getLong(2)) : new State(false, 0), user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void debit(String user, long activity, String eventId, int cost) {
        require(cost > 0, "INVALID_COST");
        require(sql.update("update wallet set points=points-? where user_id=? and points>=?",
                cost, user, cost) == 1, "INSUFFICIENT_POINTS");
        sql.update("insert into ledger values(?,?,?,'SPEND',?,0,CURRENT_TIMESTAMP)",
                "SPEND-" + eventId, user, activity, -cost);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void credit(Event event, int points) {
        require(points > 0, "INVALID_POINTS");
        sql.update("insert into ledger values(?,?,?,?,?,0,CURRENT_TIMESTAMP)",
                event.id(), event.user(), event.activity(), event.kind(), points);
        require(sql.update("update wallet set points=points+? where user_id=?",
                points, event.user()) == 1, "ACCOUNT_MISSING");
    }
}
