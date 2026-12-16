package io.growth.infra;

import io.growth.domain.*;
import io.growth.domain.Campaign.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class Catalog implements io.growth.application.Campaigns {
    private final JdbcTemplate sql;
    private final Stock stock;
    private final Map<Long, Campaign> cache = new ConcurrentHashMap<>();

    public Catalog(Shards shards, Stock stock) {
        this.sql = shards.sql(0);
        this.stock = stock;
    }

    public Campaign get(long id) {
        return cache.computeIfAbsent(id, this::load);
    }

    private record Row(String kind, long argument, Long pass, Long fail) {}

    private Node compile(Long key, Map<Long, Row> rows, Set<Long> path, Set<Long> unlimited) {
        if (key == null || !path.add(key) || path.size() > 32)
            throw new IllegalArgumentException("invalid rule path " + path);
        Row row = Objects.requireNonNull(rows.get(key), "missing node " + key);
        Node node =
                switch (row.kind) {
                    case "UNLOCK" ->
                            new Unlock(
                                    Math.toIntExact(row.argument),
                                    compile(row.pass, rows, path, unlimited),
                                    compile(row.fail, rows, path, unlimited));
                    case "STOCK" -> new Reserve(compile(row.fail, rows, path, unlimited));
                    case "FALLBACK" -> {
                        if (!unlimited.contains(row.argument))
                            throw new IllegalArgumentException("unsafe fallback");
                        yield new Consolation(row.argument);
                    }
                    default -> throw new IllegalArgumentException(row.kind);
                };
        path.remove(key);
        return node;
    }

    private Campaign load(long id) {
        if (sql.queryForObject("select count(*) from activity where id=?", Integer.class, id) == 0)
            throw new Failure("ACTIVITY_NOT_FOUND");
        Map<Long, Row> nodes = new HashMap<>();
        sql.query(
                "select * from rule_node where activity_id=?",
                rs -> {
                    nodes.put(
                            rs.getLong("node_id"),
                            new Row(
                                    rs.getString("kind"),
                                    rs.getLong("argument_value"),
                                    rs.getObject("pass_id", Long.class),
                                    rs.getObject("fail_id", Long.class)));
                },
                id);
        Set<Long> unlimited =
                new HashSet<>(
                        sql.queryForList(
                                "select id from activity_award where activity_id=? and"
                                    + " initial_stock=-1",
                                Long.class,
                                id));
        Map<Long, Prize> prizes = new HashMap<>();
        sql.query(
                """
                select p.id,a.title,a.credits,p.initial_stock,p.remaining,p.root_node
                from activity_award p join award a on a.id=p.award_id where p.activity_id=?
                """,
                rs -> {
                    long pid = rs.getLong(1);
                    int count = rs.getInt(4);
                    Node root =
                            unlimited.contains(pid)
                                    ? new Consolation(pid)
                                    : compile(
                                            rs.getObject(6, Long.class),
                                            nodes,
                                            new HashSet<>(),
                                            unlimited);
                    prizes.put(pid, new Prize(pid, rs.getString(2), rs.getInt(3), count, root));
                    if (count >= 0) stock.prepare(pid, rs.getInt(5));
                },
                id);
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
                                r.getInt("checkin_points"),
                                List.copyOf(chain),
                                Map.copyOf(pools),
                                Map.copyOf(prizes)),
                id);
    }
}
