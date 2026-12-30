package io.growth.behavior.infrastructure;

import io.growth.behavior.domain.BehaviorRepository;
import io.growth.infrastructure.datasource.Shards;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;

@Repository
public class JdbcBehaviorRepository implements BehaviorRepository {
    private final JdbcTemplate catalog;
    private final JdbcTemplate sql;

    public JdbcBehaviorRepository(Shards shards, JdbcTemplate sql) {
        this.catalog = shards.sql(0);
        this.sql = sql;
    }

    @Override
    public Rule rule(String code) {
        return catalog.query("select * from behavior_reward where behavior_code=?",
                r -> r.next() ? new Rule(r.getInt("reward_points"), "DAY".equals(r.getString("limit_type")),
                        r.getInt("limit_count"), r.getBoolean("enabled")) : null, code);
    }

    @Override
    public boolean exists(String eventId) {
        return sql.queryForObject("select count(*) from behavior_record where event_id=?",
                Integer.class, eventId) > 0;
    }

    @Override
    public int count(String user, String code, LocalDate date) {
        String count = "select count(*) from behavior_record where user_id=? and behavior_code=?";
        return date != null
                ? sql.queryForObject(count + " and earned_on=?", Integer.class, user, code, date)
                : sql.queryForObject(count, Integer.class, user, code);
    }

    @Override
    public void insert(String id, String user, String code, LocalDate date) {
        sql.update("insert into behavior_record values(?,?,?,?)", id, user, code, date);
    }
}
