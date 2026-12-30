package io.growth.wallet.infrastructure;

import io.growth.shared.event.Event;
import io.growth.wallet.domain.WalletRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWalletRepository implements WalletRepository {
    private final JdbcTemplate sql;

    public JdbcWalletRepository(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public long balance(String user) {
        return sql.query("select points from wallet where user_id=?",
                r -> r.next() ? r.getLong(1) : 0L, user);
    }

    @Override
    public void createIfAbsent(String user) {
        sql.update("insert into wallet values(?,0,false) on duplicate key update user_id=user_id", user);
    }

    @Override
    public State lock(String user) {
        return sql.query("select blocked,points from wallet where user_id=? for update",
                r -> r.next() ? new State(r.getBoolean(1), r.getLong(2)) : new State(false, 0), user);
    }

    @Override
    public boolean subtractIfSufficient(String user, int cost) {
        return sql.update("update wallet set points=points-? where user_id=? and points>=?",
                cost, user, cost) == 1;
    }

    @Override
    public boolean add(String user, int points) {
        return sql.update("update wallet set points=points+? where user_id=?", points, user) == 1;
    }

    @Override
    public void recordSpend(String id, String user, long activity, int cost) {
        sql.update("insert into ledger values(?,?,?,'SPEND',?,0,CURRENT_TIMESTAMP)",
                id, user, activity, -cost);
    }

    @Override
    public void recordCredit(Event event, int points) {
        sql.update("insert into ledger values(?,?,?,?,?,0,CURRENT_TIMESTAMP)",
                event.id(), event.user(), event.activity(), event.kind(), points);
    }
}
