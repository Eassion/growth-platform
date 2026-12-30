package io.growth.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.rule.RuleContext;
import io.growth.activity.domain.rule.node.StockNode;
import io.growth.activity.domain.rule.node.UnlockNode;
import io.growth.activity.domain.Accounts;
import io.growth.activity.domain.Campaign;
import io.growth.activity.domain.DrawTemplate.*;
import io.growth.activity.infrastructure.jobs.Recovery;
import io.growth.infrastructure.messaging.OutboxWorker;
import io.growth.activity.infrastructure.persistence.Catalog;
import io.growth.activity.infrastructure.stock.LocalStock;
import io.growth.activity.infrastructure.stock.StockSync;
import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.datasource.Shards;
import io.growth.infrastructure.messaging.EventLog;
import io.growth.infrastructure.messaging.EventRowMapper;
import io.growth.shared.event.Event;
import io.growth.shared.exception.Failure;
import io.growth.wallet.application.PointsWallet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

@LocalPlatformTest
class ActivityTest {
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired EventLog events;
    @Autowired Catalog catalog;
    @Autowired Recovery recovery;
    @Autowired OutboxWorker worker;
    @Autowired DrawService draws;
    @Autowired Campaign.Stock stock;
    @Autowired Shards shards;
    @Autowired StockSync sync;

    @Test
    void sharesRuleNodesOnlyWithinOneActivity() {
        var prizes = catalog.get(3).prizes();
        var stockNode = assertInstanceOf(StockNode.class, prizes.get(302L).root());
        var unlock = assertInstanceOf(UnlockNode.class, prizes.get(304L).root());
        assertSame(stockNode, prizes.get(303L).root());
        assertSame(stockNode, unlock.pass());
        assertSame(stockNode.empty(), unlock.fail());
        assertSame(prizes.get(301L).root(), unlock.fail());

        var other = assertInstanceOf(UnlockNode.class, catalog.get(2).prizes().get(202L).root());
        assertNotSame(unlock, other);
        assertNotSame(stockNode, other.pass());
        assertEquals(201, other.decide(new RuleContext(202, 5, 1, "early", stock)));
        assertEquals(301, unlock.decide(new RuleContext(304, 5, 1, "early", stock)));
    }

    @Test
    void drawRules() {
        Campaign c = catalog.get(1);
        assertEquals(20, c.select(new Campaign.Player(false, 100), Instant.now()));
        assertEquals(10, c.select(new Campaign.Player(false, 99), Instant.now()));
        assertThrows(
                Failure.class, () -> c.select(new Campaign.Player(true, 200), Instant.now()));
        assertThrows(
                Failure.class, () -> c.select(new Campaign.Player(false, -1), Instant.now()));
        assertThrows(Failure.class, () -> c.select(new Campaign.Player(false, 0), c.closes()));
        LocalStock inventory = new LocalStock();
        inventory.prepare(103, 1);
        var node = c.prizes().get(103L).root();
        assertEquals(101, node.decide(new RuleContext(103, 1, 1, "a", inventory)));
        assertEquals(103, node.decide(new RuleContext(103, 2, 1, "b", inventory)));
        assertEquals(103, node.decide(new RuleContext(103, 2, 1, "b", inventory)));
        assertEquals(101, node.decide(new RuleContext(103, 3, 1, "c", inventory)));
    }

    void fund(String user) {
        var c = catalog.get(1);
        rewards.checkin(user);
        rewards.checkin(user);
        assertEquals(20, wallets.balance(user));
        accounts.exchange(user, c, "exchange");
        accounts.exchange(user, c, "exchange");
        assertEquals(10, wallets.balance(user));
        assertEquals(new Accounts.Balance(3, 0, 0), accounts.balance(user, 1));
    }

    @Test
    void concurrentReplayAndRecovery() throws Exception {
        String user = "replay";
        fund(user);
        Request request = new Request(user, 1, "draw");
        ExecutorService executor = Executors.newFixedThreadPool(12);
        try {
            var results =
                    executor.invokeAll(
                            Collections.nCopies(48, (Callable<Result>) () -> draws.draw(request)));
            for (var result : results) assertEquals(results.get(0).get(), result.get());
        } finally {
            executor.shutdownNow();
        }
        worker.publish();
        var sql = shards.sql(Shards.locate(user).db());
        Event event =
                sql.queryForObject(
                        "select * from outbox where user_id=? and kind='AWARD'", EventRowMapper::read, user);
        events.consume(user, event);
        assertEquals(10 + event.amount(), wallets.balance(user));
        assertEquals(new Accounts.Balance(2, 1, 1), accounts.balance(user, 1));
        Order pending =
                accounts.claim(user, catalog.get(1), "resume", Instant.now().minusSeconds(9));
        stock.reserve(pending.candidate(), pending.id());
        recovery.resume();
        sync.flush();
        sync.flush();
        assertEquals(2, accounts.balance(user, 1).completed());
        assertEquals(
                1,
                shards.sql(0)
                        .queryForObject(
                                "select count(*) from stock_receipt where order_id=?",
                                Integer.class,
                                pending.id()));
    }

    @Test
    void routesAndQuota() {
        Set<Shards.Route> routes = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            String user = "shard" + i;
            var route = Shards.locate(user);
            routes.add(route);
            fund(user);
            for (int n = 0; n < 3; n++) draws.draw(new Request(user, 1, "draw" + n));
            assertThrows(Failure.class, () -> draws.draw(new Request(user, 1, "extra")));
            assertEquals(
                    3,
                    shards.sql(route.db())
                            .queryForObject(
                                    "select count(*) from draw_order"
                                            + route.suffix()
                                            + " where user_id=?",
                                    Integer.class,
                                    user));
        }
        assertEquals(8, routes.size());
    }

    @Test
    void concurrentDistinctDrawsCannotOverdraw() throws Exception {
        String user = "one-wallet";
        fund(user);
        var pool = Executors.newFixedThreadPool(12);
        try {
            var calls = IntStream.range(0, 32).<Callable<Boolean>>mapToObj(i -> () -> {
                try {
                    draws.draw(new Request(user, 1, "draw-" + i));
                    return true;
                } catch (Failure error) {
                    assertEquals("NO_TICKETS", error.getMessage());
                    return false;
                }
            }).toList();
            int successes = 0;
            for (var result : pool.invokeAll(calls)) if (result.get()) successes++;
            assertEquals(3, successes);
            assertEquals(10, wallets.balance(user));
            assertEquals(new Accounts.Balance(0, 3, 3), accounts.balance(user, 1));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void limitsAndRollback() {
        String user = "december";
        var sql = shards.sql(Shards.locate(user).db());
        var c = catalog.get(1);
        assertThrows(Failure.class, () -> accounts.exchange(user, c, "broke"));
        assertEquals(
                0,
                sql.queryForObject(
                        "select count(*) from outbox where user_id=?", Integer.class, user));
        fund(user);
        sql.update("update wallet set blocked=true where user_id=?", user);
        var r = new Request(user, 1, "one");
        assertEquals("BLOCKED", assertThrows(Failure.class, () -> draws.draw(r)).getMessage());
        sql.update("update wallet set blocked=false where user_id=?", user);
        Instant day = Instant.parse("2027-01-30T15:59:59Z");
        sql.update(
                "update account set"
                    + " day_key='2027-01-30',used_day=30,month_key='2027-01',used_month=300 where"
                    + " user_id=?",
                user);
        assertThrows(Failure.class, () -> accounts.claim(user, c, "one", day));
        assertThrows(Failure.class, () -> accounts.claim(user, c, "one", day.plusSeconds(1)));
        assertEquals(3, accounts.balance(user, 1).tickets());
        accounts.claim(user, c, "one", day.plusSeconds(86401));
        assertEquals(2, accounts.balance(user, 1).tickets());
        assertEquals(
                1,
                sql.queryForObject(
                        "select used_month from account where user_id=?", Integer.class, user));
        assertEquals(
                1,
                sql.queryForObject(
                        "select used_day from account where user_id=?", Integer.class, user));
    }

    @Test
    void rejectsCycles() {
        var db = shards.sql(0);
        db.update(
                "insert into activity select"
                    + " 9,opens_at,closes_at,point_cost,ticket_pack,daily_limit,monthly_limit,total_limit"
                    + " from activity where id=1");
        db.update("insert into activity_award values(901,9,1,10,10,1)");
        db.update("insert into rule_node values(9,1,'UNLOCK',2,1,1)");
        assertThrows(IllegalArgumentException.class, () -> catalog.get(9));
    }
}
