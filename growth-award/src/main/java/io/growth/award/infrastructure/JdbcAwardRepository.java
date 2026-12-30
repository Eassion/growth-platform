package io.growth.award.infrastructure;

import io.growth.award.domain.Award;
import io.growth.award.domain.AwardRepository;
import io.growth.award.domain.Reward.Type;
import io.growth.shared.event.Event;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAwardRepository implements AwardRepository {
    private final JdbcTemplate sql;

    public JdbcAwardRepository(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public void save(String id, String user, long activity, String order, long prize, String title,
                     Type type, long value) {
        sql.update("""
                insert into award_record
                (event_id,order_id,user_id,activity_id,prize_id,title,award_type,award_value,status,created_at)
                values(?,?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP)
                """, id, order, user, activity, prize, title, type.name(), value);
    }

    private static final String COLUMNS =
            "select order_id,prize_id,title,award_type,award_value,status from award_record ";

    @Override
    public Award find(String user, long activity, String order) {
        return sql.query(COLUMNS + "where user_id=? and activity_id=? and order_id=?",
                r -> r.next() ? new Award(r.getString(1), r.getLong(2), r.getString(3),
                        Type.valueOf(r.getString(4)), r.getLong(5), r.getString(6)) : null,
                user, activity, order);
    }

    @Override
    public Award lock(Event event) {
        return sql.queryForObject(COLUMNS + "where event_id=? and user_id=? and activity_id=? for update",
                (r, i) -> new Award(r.getString(1), r.getLong(2), r.getString(3),
                        Type.valueOf(r.getString(4)), r.getLong(5), r.getString(6)),
                event.id(), event.user(), event.activity());
    }

    @Override
    public boolean complete(String id, String status) {
        return sql.update("""
                update award_record set status=?,processed_at=CURRENT_TIMESTAMP
                where event_id=? and status='PENDING'
                """, status, id) == 1;
    }

    @Override
    public void extendMembership(String user, long durationMillis) {
        sql.update("insert into membership values(?,0) on duplicate key update user_id=user_id", user);
        sql.update("update membership set expires_ms=greatest(expires_ms,?)+? where user_id=?",
                System.currentTimeMillis(), durationMillis, user);
    }

    @Override
    public void recordTickets(Event event, int tickets) {
        sql.update("insert into ledger values(?,?,?,?,0,?,CURRENT_TIMESTAMP)",
                event.id(), event.user(), event.activity(), event.kind(), tickets);
    }

    @Override
    public boolean addTickets(String user, Long activity, int tickets) {
        return sql.update("update account set tickets=tickets+? where user_id=? and activity_id=?",
                tickets, user, activity) == 1;
    }
}
