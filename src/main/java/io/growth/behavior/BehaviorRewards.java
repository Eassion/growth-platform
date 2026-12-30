package io.growth.behavior;

import io.growth.application.Event;
import io.growth.infra.Routed;
import io.growth.infra.Shards;
import io.growth.wallet.PointsWallet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static io.growth.domain.Failure.require;

@Service
public class BehaviorRewards {
    private record Rule(int points, boolean daily, int limit, boolean enabled) {}

    private final JdbcTemplate catalog;
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final PointsWallet wallets;
    private final Event.Outbox events;

    public BehaviorRewards(Shards shards, JdbcTemplate sql, TransactionTemplate tx,
                           PointsWallet wallets, Event.Outbox events) {
        this.catalog = shards.sql(0);
        this.sql = sql;
        this.tx = tx;
        this.wallets = wallets;
        this.events = events;
    }

    @Routed
    public boolean checkedInToday(String user) {
        return sql.queryForObject("""
                select count(*) from behavior_record
                where user_id=? and behavior_code='CHECK_IN' and earned_on=?
                """, Integer.class, user, LocalDate.now(ZoneId.of("Asia/Shanghai"))) > 0;
    }

    @Routed
    public String checkin(String user) {
        return reward(user, "CHECK_IN", null);
    }

    // Only trusted callers supply business IDs. Check-in always uses the server date.
    @Routed
    public String reward(String user, String code, String businessId) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        if ("CHECK_IN".equals(code)) businessId = today.toString();
        require(code != null && code.matches("[A-Z_]{1,32}") && businessId != null
                && !businessId.isBlank(), "INVALID_BEHAVIOR");
        String key = user + ":" + code + ":" + businessId;
        String id = "REBATE-" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        Rule rule = catalog.query("select * from behavior_reward where behavior_code=?",
                r -> r.next() ? new Rule(r.getInt("reward_points"), "DAY".equals(r.getString("limit_type")),
                        r.getInt("limit_count"), r.getBoolean("enabled")) : null, code);
        return tx.execute(status -> {
            // Serialize before the first snapshot read, including concurrent first-time users.
            var wallet = wallets.openAndLock(user);
            if (sql.queryForObject("select count(*) from behavior_record where event_id=?",
                    Integer.class, id) > 0) return id;
            require(rule != null && rule.enabled(), "BEHAVIOR_DISABLED");
            require(!wallet.blocked(), "BLOCKED");
            String count = "select count(*) from behavior_record where user_id=? and behavior_code=?";
            int used = rule.daily()
                    ? sql.queryForObject(count + " and earned_on=?", Integer.class, user, code, today)
                    : sql.queryForObject(count, Integer.class, user, code);
            require(used < rule.limit(), "BEHAVIOR_LIMIT");
            sql.update("insert into behavior_record values(?,?,?,?)", id, user, code, today);
            events.enqueue(new Event(id, user, null, "REBATE", rule.points()));
            return id;
        });
    }
}
