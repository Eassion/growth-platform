package io.growth.activity.infrastructure.persistence;

import io.growth.activity.domain.Campaign.*;
import io.growth.activity.domain.Campaign;
import io.growth.activity.domain.Campaigns;
import io.growth.activity.domain.Lottery;
import io.growth.activity.domain.rule.*;
import io.growth.award.domain.Reward;
import io.growth.infrastructure.datasource.Shards;
import io.growth.shared.exception.Failure;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class Catalog implements Campaigns {
    private final JdbcTemplate sql;
    private final Stock stock;
    private final ObjectMapper mapper;
    private final RuleTreeBuilder ruleTrees;
    private final Map<Long, Campaign> cache = new ConcurrentHashMap<>();

    public Catalog(Shards shards, Stock stock, ObjectMapper mapper, RuleTreeBuilder ruleTrees) {
        this.sql = shards.sql(0);
        this.stock = stock;
        this.mapper = mapper;
        this.ruleTrees = ruleTrees;
    }

    public Campaign get(long id) {
        return cache.computeIfAbsent(id, this::load);
    }

    private long number(JsonNode config, String key) {
        JsonNode value = config.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong())
            throw new IllegalArgumentException("invalid reward parameter " + key);
        return value.longValue();
    }

    private Reward parseReward(String typeName, String json) {
        try {
            Reward.Type type = Reward.Type.valueOf(typeName);
            JsonNode config = mapper.readTree(json);
            if (type == Reward.Type.CREDIT && config.size() == 2)
                return new Reward(type, number(config, "min"), number(config, "max"));
            if (config.size() != 1) throw new IllegalArgumentException("invalid reward config");
            String key = switch (type) {
                case CREDIT -> "amount";
                case COUPON -> "couponId";
                case MEMBER -> "days";
                case TICKET -> "count";
                case PHYSICAL -> "skuId";
            };
            long value = number(config, key);
            return new Reward(type, value, value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("invalid reward JSON", e);
        }
    }

    private Campaign load(long id) {
        if (sql.queryForObject("select count(*) from activity where id=?", Integer.class, id) == 0)
            throw new Failure("ACTIVITY_NOT_FOUND");
        Map<Long, RuleConfig> nodes = new HashMap<>();
        sql.query(
                "select * from rule_node where activity_id=?",
                rs -> {
                    nodes.put(
                            rs.getLong("node_id"),
                            new RuleConfig(
                                    rs.getString("kind"),
                                    rs.getLong("argument_value"),
                                    rs.getObject("pass_id", Long.class),
                                    rs.getObject("fail_id", Long.class)));
                },
                id);
        record Award(long id, String title, Reward reward, int stock, int remaining, Long root) {}
        Set<Long> unlimited = new HashSet<>();
        List<Award> awards = sql.query(
                """
                select p.id,a.title,a.award_type,a.award_config,p.initial_stock,p.remaining,p.root_node
                from activity_award p join award a on a.id=p.award_id where p.activity_id=?
                """,
                (rs, index) -> {
                    long pid = rs.getLong(1);
                    int count = rs.getInt("initial_stock");
                    Reward reward = parseReward(rs.getString("award_type"), rs.getString("award_config"));
                    Long root = rs.getObject("root_node", Long.class);
                    if (count < -1 || (count == -1 && reward.type() != Reward.Type.CREDIT))
                        throw new IllegalArgumentException("invalid unlimited reward " + pid);
                    if (count == -1) unlimited.add(pid);
                    return new Award(pid, rs.getString("title"), reward, count, rs.getInt("remaining"), root);
                },
                id);
        var trees = ruleTrees.forActivity(nodes, unlimited);
        Map<Long, Prize> prizes = new HashMap<>();
        for (Award award : awards) {
            RuleNode root = trees.rootFor(award.id(), award.root());
            prizes.put(award.id(), new Prize(award.id(), award.title(), award.reward(), award.stock(), root));
        }
        for (Award award : awards) {
            if (award.stock() >= 0) stock.prepare(award.id(), award.remaining());
        }
        Map<Long, Lottery> pools = new HashMap<>();
        sql.query(
                "select pool_id,algorithm from activity_pool where activity_id=?",
                rs -> {
                    long pool = rs.getLong(1);
                    var entries =
                            sql.query(
                                    """
select prize_id,weight from pool_award where activity_id=? and pool_id=? order by prize_id
""",
                                    (r, n) -> new Lottery.Entry(r.getLong(1), r.getInt(2)),
                                    id,
                                    pool);
                    pools.put(
                            pool, new Lottery(Lottery.Algorithm.valueOf(rs.getString(2)), entries));
                },
                id);
        List<Gate> chain = new ArrayList<>();
        List<Gate> selectors = new ArrayList<>();
        boolean blacklist = false, hasDefault = false;
        for (var rule :
                sql.queryForList(
                        "select * from pool_rule where activity_id=? order by priority_no", id)) {
            String code = (String) rule.get("rule_code");
            Long pool = (Long) rule.get("pool_id");
            Gate gate = Campaign.gate(code, (Integer) rule.get("threshold_value"), pool);
            if (code.equals("BLACKLIST") || code.equals("MIN_POINTS")) {
                chain.add(gate);
                blacklist |= code.equals("BLACKLIST");
            } else {
                if (hasDefault || !pools.containsKey(pool))
                    throw new IllegalArgumentException("invalid selector");
                selectors.add(gate);
                hasDefault = code.equals("DEFAULT");
            }
        }
        if (!blacklist || !hasDefault) throw new IllegalArgumentException("missing mandatory gate");
        chain.addAll(selectors);
        return sql.queryForObject(
                "select * from activity where id=?",
                (r, n) ->
                        new Campaign(
                                id,
                                r.getTimestamp("opens_at").toInstant(),
                                r.getTimestamp("closes_at").toInstant(),
                                r.getInt("point_cost"),
                                r.getInt("ticket_pack"),
                                r.getInt("daily_limit"),
                                r.getInt("monthly_limit"),
                                r.getInt("total_limit"),
                                List.copyOf(chain),
                                Map.copyOf(pools),
                                Map.copyOf(prizes)),
                id);
    }
}
