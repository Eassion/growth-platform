package io.growth;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.growth.application.*;
import io.growth.activity.*;
import io.growth.behavior.BehaviorRewards;
import io.growth.wallet.PointsWallet;
import io.growth.domain.*;
import io.growth.domain.DrawTemplate.*;
import io.growth.infra.*;
import io.growth.rule.RuleContext;
import io.growth.rule.node.StockNode;
import io.growth.rule.node.UnlockNode;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

@SpringBootTest(
        properties = {
            "growth.poll=3600000",
            "growth.jdbc=jdbc:h2:mem:test_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE"
        })
@AutoConfigureMockMvc
class PlatformTest {
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired EventLog events;
    @Autowired Catalog catalog;
    @Autowired Recovery recovery;
    @Autowired DrawService draws;
    @Autowired Campaign.Stock stock;
    @Autowired Shards shards;
    @Autowired StockSync sync;
    @Autowired MockMvc http;
    @Autowired Traffic traffic;

    @Test
    void exactDistribution() {
        var entries =
                List.of(new Lottery.Entry(1, 2), new Lottery.Entry(2, 1), new Lottery.Entry(4, 5));
        for (var algorithm : Lottery.Algorithm.values()) {
            var lottery = new Lottery(algorithm, entries);
            assertArrayEquals(
                    new long[] {1, 1, 2, 4, 4, 4, 4, 4},
                    IntStream.range(0, 8).mapToLong(lottery::at).toArray());
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lottery(Lottery.Algorithm.TABLE, List.of()));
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

    @Test
    void checkinIsPlatformWideAndExchangeIsActivityScoped() throws Exception {
        String user = "global";
        String path = "/users/" + user;
        String response = http.perform(post(path + "/checkin")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        http.perform(post(path + "/checkin")).andExpect(content().string(response));
        http.perform(post("/activities/2" + path + "/checkin")).andExpect(status().isNotFound());
        var db = shards.sql(Shards.locate(user).db());
        assertEquals(0, db.queryForObject("select count(*) from account where user_id=?", Integer.class, user));
        recovery.publish();
        http.perform(get(path + "/wallet")).andExpect(jsonPath("$.points").value(20));
        assertEquals(1, db.queryForObject("select count(*) from ledger where user_id=? and activity_id is null",
                Integer.class, user));
        for (long id : List.of(1L, 2L)) accounts.exchange(user, catalog.get(id), "same");
        recovery.publish();
        assertEquals(0, wallets.balance(user));
        assertEquals(3, accounts.balance(user, 1).tickets());
        assertEquals(3, accounts.balance(user, 2).tickets());
    }

    @Test
    void playerQueriesAreScopedToTheCurrentUser() throws Exception {
        String user = "arcade";
        String path = "/users/" + user;
        http.perform(get(path + "/checkin")).andExpect(jsonPath("$.checkedIn").value(false));
        rewards.checkin(user);
        http.perform(get(path + "/checkin")).andExpect(jsonPath("$.checkedIn").value(true));
        recovery.publish();
        accounts.exchange(user, catalog.get(3), "pack");
        recovery.publish();
        var result = draws.draw(new Request(user, 3, "spin"));
        http.perform(get(path + "/awards")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].activity").value(3))
                .andExpect(jsonPath("$[0].createdAt").isString())
                .andExpect(jsonPath("$[0].award.orderId").value(result.orderId()))
                .andExpect(jsonPath("$[0].award.status").value("PENDING"));
        recovery.publish();
        http.perform(get(path + "/awards")).andExpect(jsonPath("$[0].award.status").value("ISSUED"));
        http.perform(get("/users/other-player/awards")).andExpect(jsonPath("$").isEmpty());
        http.perform(get("/users/INVALID/checkin")).andExpect(status().isBadRequest());
    }

    @Test
    void concurrentBehaviorLimitsAndLifetimeReplay() throws Exception {
        String user = "behavior";
        var pool = Executors.newFixedThreadPool(8);
        try {
            var calls = IntStream.range(0, 20).<Callable<String>>mapToObj(i -> () -> {
                try {
                    return rewards.reward(user, "SHARE", "post-" + i);
                } catch (Failure failure) {
                    assertEquals("BEHAVIOR_LIMIT", failure.getMessage());
                    return null;
                }
            }).toList();
            Set<String> ids = new HashSet<>();
            for (var result : pool.invokeAll(calls)) ids.add(result.get());
            ids.remove(null);
            assertEquals(3, ids.size());
        } finally {
            pool.shutdownNow();
        }
        String id = rewards.reward(user, "REGISTER", "registration");
        var db = shards.sql(Shards.locate(user).db());
        db.update("update behavior_record set earned_on='2020-01-01' where user_id=?", user);
        assertEquals(id, rewards.reward(user, "REGISTER", "registration"));
        assertEquals("BEHAVIOR_LIMIT", assertThrows(Failure.class,
                () -> rewards.reward(user, "REGISTER", "other")).getMessage());
        rewards.reward(user, "SHARE", "new-day");
        recovery.publish();
        assertEquals(90, wallets.balance(user));
    }

    void fund(String user) {
        var c = catalog.get(1);
        rewards.checkin(user);
        rewards.checkin(user);
        recovery.publish();
        assertEquals(20, wallets.balance(user));
        accounts.exchange(user, c, "exchange");
        accounts.exchange(user, c, "exchange");
        recovery.publish();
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
        recovery.publish();
        var sql = shards.sql(Shards.locate(user).db());
        Event event =
                sql.queryForObject(
                        "select * from outbox where user_id=? and kind='AWARD'", Event::read, user);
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
    void onlyConfirmedEventsLeaveTheRetryQueue() {
        recovery.publish();
        String ok = rewards.checkin("ack0");
        rewards.checkin("ack1");
        String missing = rewards.checkin("ack2");
        var worker = new Recovery(shards, event -> {
            if (event.id().equals(missing))
                return CompletableFuture.failedFuture(new TimeoutException("lost confirm"));
            return CompletableFuture.completedFuture(event.id().equals(ok));
        }, draws);
        worker.publish();
        for (String user : List.of("ack0", "ack1", "ack2")) {
            var sql = shards.sql(Shards.locate(user).db());
            assertEquals(user.equals("ack0"), sql.queryForObject(
                    "select sent from outbox where user_id=?", Boolean.class, user));
            sql.update("update outbox set retry_at=0 where user_id=?", user);
        }
        recovery.reconcile();
        recovery.publish();
        assertEquals(20, wallets.balance("ack0"));
        assertEquals(20, wallets.balance("ack1"));
        assertEquals(20, wallets.balance("ack2"));
    }

    @Test
    void publisherWaitsOutsideTransactionAndOtherWorkersSkipLeasedEvents() throws Exception {
        recovery.publish();
        String id = rewards.checkin("leased");
        var sent = new CountDownLatch(1);
        var ack = new CompletableFuture<Boolean>();
        var first = new Recovery(shards, event -> {
            assertEquals(id, event.id());
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive());
            sent.countDown();
            return ack;
        }, draws);
        var job = CompletableFuture.runAsync(first::publish);
        try {
            assertTrue(sent.await(3, TimeUnit.SECONDS));
            new Recovery(shards, event -> fail("event already leased"), draws).publish();
        } finally {
            ack.complete(true);
            job.get(5, TimeUnit.SECONDS);
        }
        var sql = shards.sql(Shards.locate("leased").db());
        assertEquals(1, sql.queryForObject(
                "select attempts from outbox where event_id=? and sent=true", Integer.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.reconcile();
        recovery.publish();
    }

    @Test
    void duplicateConsumerCallsCreditOnceAndMissingAccountRollsBack() throws Exception {
        String user = "delivery";
        var sql = shards.sql(Shards.locate(user).db());
        String id = rewards.checkin(user);
        Event event = sql.queryForObject("select * from outbox where event_id=?", Event::read, id);
        sql.update("delete from wallet where user_id=?", user);
        assertEquals("ACCOUNT_MISSING", assertThrows(Failure.class,
                () -> events.consume(user, event)).getMessage());
        assertEquals(0, sql.queryForObject(
                "select count(*) from ledger where event_id=?", Integer.class, id));
        sql.update("insert into wallet values(?,0,false)", user);
        var pool = Executors.newFixedThreadPool(8);
        try {
            Callable<Void> delivery = () -> {
                events.consume(user, event);
                return null;
            };
            for (var call : pool.invokeAll(Collections.nCopies(24, delivery))) call.get();
            assertEquals(20, wallets.balance(user));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void outboxRetriesAndReconciles() {
        String user = "recover";
        var sql = shards.sql(Shards.locate(user).db());
        String id = rewards.checkin(user);
        var down =
                new Recovery(
                        shards,
                        e -> {
                            throw new java.io.IOException("broker offline");
                        },
                        draws);
        down.publish();
        assertEquals(0, wallets.balance(user));
        assertEquals(
                1,
                sql.queryForObject(
                        "select attempts from outbox where event_id=?", Integer.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        new Recovery(shards, e -> CompletableFuture.completedFuture(true), draws).publish();
        assertTrue(
                sql.queryForObject("select sent from outbox where event_id=?", Boolean.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.reconcile();
        recovery.publish();
        assertEquals(20, wallets.balance(user));
        assertEquals(
                3,
                sql.queryForObject(
                        "select attempts from outbox where event_id=?", Integer.class, id));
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

    @Test
    void dailyUnlockUsesThePersistedOrdinalEvenOnRecovery() throws Exception {
        String user = "daily";
        Campaign campaign = catalog.get(2);
        rewards.checkin(user);
        recovery.publish();
        accounts.exchange(user, campaign, "pack");
        accounts.exchange(user, campaign, "extra");
        recovery.publish();
        Instant first = Instant.parse("2026-01-01T15:59:00Z");
        for (int n = 1; n <= 4; n++) {
            Order order = accounts.claim(user, campaign, "r"+n, first.plusSeconds(n == 4 ? 60 : n));
            assertEquals(n == 4 ? 1 : n, order.dayDrawNo());
        }
        // Revisit the third order after midnight and out of order.
        Result third = draws.draw(new Request(user, 2, "r3"));
        assertEquals(202, third.prize());
        assertEquals(third, draws.draw(new Request(user, 2, "r3")));
        assertEquals("PENDING", accounts.award(user, 2, third.orderId()).status());
        for (int n : List.of(1, 2, 4))
            assertEquals(201, draws.draw(new Request(user, 2, "r"+n)).prize());
        recovery.publish();
        assertEquals(3, wallets.balance(user));
        assertEquals(new Accounts.Balance(2, 4, 4), accounts.balance(user, 2));
        String suffix = "/awards/" + third.orderId();
        http.perform(get("/activities/2/users/daily" + suffix))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ISSUED"))
                .andExpect(jsonPath("$.type").value("COUPON")).andExpect(jsonPath("$.value").value(1001));
        http.perform(get("/activities/2/users/other" + suffix)).andExpect(status().isNotFound());
        var empty = new LocalStock();
        empty.prepare(202, 0);
        assertEquals(201, campaign.prizes().get(202L).root()
                .decide(new RuleContext(202, 9, 3, "empty", empty)));
    }

    @Test
    void rewardSnapshotAndReplayedDelivery() {
        var db = shards.sql(0);
        for (int awardId : List.of(5, 6, 7, 8)) {
            long id = 5000 + awardId;
            String user = "reward" + id;
            db.update("insert into activity select ?,opens_at,closes_at,point_cost,ticket_pack,daily_limit,"
                    + "monthly_limit,total_limit from activity where id=1", id);
            db.update("insert into activity_pool values(?,1,'TABLE')", id);
            db.update("insert into pool_rule values(?,1,'BLACKLIST',0,null),(?,2,'DEFAULT',0,1)",id,id);
            db.update("insert into activity_award values(?,?,?,2,2,1),(?,?,1,-1,-1,null)",id,id,awardId,-id,id);
            db.update("insert into rule_node values(?,1,'STOCK',0,null,2),(?,2,'FALLBACK',?,null,null)",id,id,-id);
            db.update("insert into pool_award values(?,1,?,1)",id,id);
            var campaign = catalog.get(id);
            rewards.checkin(user);
            recovery.publish();
            accounts.exchange(user, campaign, "pay");
            recovery.publish();
            var order = draws.draw(new Request(user,id,"draw"));
            var pending = accounts.award(user,id,order.orderId());
            assertEquals("PENDING",pending.status());
            recovery.publish();
            var sql = shards.sql(Shards.locate(user).db());
            Event event = sql.queryForObject("select * from outbox where event_id=?",
                    Event::read,"AWARD-"+order.orderId());
            String expires = "select expires_ms from membership where user_id=?";
            long until = awardId == 7 ? sql.queryForObject(expires,Long.class,user) : 0;
            events.consume(user,event);
            var receipt = accounts.award(user,id,order.orderId());
            assertEquals(pending.value(),receipt.value());
            assertEquals(awardId == 8 ? "AWAITING_SHIPMENT" : "ISSUED", receipt.status());
            var balance = accounts.balance(user,id);
            assertEquals(awardId == 6 ? 4 : 2,balance.tickets());
            assertEquals(awardId == 5 ? 10 + pending.value() : 10,wallets.balance(user));
            if (awardId == 5) assertTrue(receipt.value() >= 1 && receipt.value() <= 10);
            if (awardId == 7) {
                assertTrue(until > System.currentTimeMillis() + Duration.ofDays(6).toMillis());
                assertEquals(until,sql.queryForObject(expires,Long.class,user));
            }
            if (awardId == 8) assertEquals(2001,receipt.value());
            sql.update("update outbox set retry_at=0 where event_id=?",event.id());
            recovery.reconcile();
            assertTrue(sql.queryForObject("select sent from outbox where event_id=?",Boolean.class,event.id()));
        }
    }

    @Test
    void httpGuard() throws Exception {
        String path = "/activities/1/users/http/draw";
        try {
            traffic.configure(0);
            http.perform(post(path).header("Idempotency-Key", "x"))
                    .andExpect(status().isServiceUnavailable());
            traffic.configure(1);
            http.perform(post(path).header("Idempotency-Key", "x"))
                    .andExpect(status().isConflict());
            http.perform(post(path).header("Idempotency-Key", "x"))
                    .andExpect(status().isTooManyRequests());
        } finally {
            traffic.configure(100);
        }
    }
}
