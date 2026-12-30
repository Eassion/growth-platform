package io.growth.integration;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.Accounts;
import io.growth.activity.domain.Campaign;
import io.growth.activity.domain.DrawTemplate.*;
import io.growth.infrastructure.messaging.OutboxWorker;
import io.growth.activity.infrastructure.persistence.Catalog;
import io.growth.activity.infrastructure.stock.StockSync;
import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.datasource.Shards;
import io.growth.infrastructure.messaging.EventRowMapper;
import io.growth.shared.event.Event;
import io.growth.shared.exception.Failure;
import io.growth.wallet.application.PointsWallet;

import org.apache.curator.framework.*;
import org.apache.curator.retry.RetryOneTime;
import org.apache.curator.test.TestingServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

@EnabledIfEnvironmentVariable(named = "GROWTH_IT", matches = "true")
@SpringBootTest(properties = {"growth.poll=3600000", "growth.demo=true"})
@ActiveProfiles("live")
@AutoConfigureMockMvc
class MiddlewareTest {
    static TestingServer server;
    static final String name = "it" + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry props) throws Exception {
        server = new TestingServer();
        props.add("growth.zk", server::getConnectString);
        props.add("growth.namespace", () -> name);
        props.add(
                "growth.jdbc",
                () ->
                        "jdbc:mysql://"
                                + System.getenv("MYSQL_HOST")
                                + "/growth_it_{db}?connectionTimeZone=%2B08:00&forceConnectionTimeZoneToSession=true");
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) server.close();
    }

    @Autowired StringRedisTemplate redis;
    @Autowired MockMvc http;
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired OutboxWorker jobs;
    @Autowired DrawService draws;
    @Autowired Shards shards;
    @Autowired Catalog catalog;
    @Autowired StockSync sync;
    @Autowired Event.Publisher sender;
    @Autowired Campaign.Stock stock;

    @Test
    void live() throws Exception {
        String prefix = "{" + name + "}:";
        String user = name + "vip";
        for (long prize : List.of(102L, 103L)) {
            int left =
                    shards.sql(0)
                            .queryForObject(
                                    "select remaining from activity_award where id=?",
                                    Integer.class,
                                    prize);
            redis.opsForValue().set(prefix + "left:" + prize, Integer.toString(left));
        }
        assertThrows(IllegalStateException.class, () -> stock.reserve(404L, "missing"));
        var activity = catalog.get(1);
        String path = "/activities/1/users/" + user + "/draw";
        try (var client =
                CuratorFrameworkFactory.newClient(
                        server.getConnectString(), new RetryOneTime(100))) {
            client.start();
            String node = "/" + name + "/draw-qps";
            client.create().creatingParentsIfNeeded().forPath(node, "500".getBytes());
            await().untilAsserted(
                            () ->
                                    http.perform(post(path).header("Idempotency-Key", "once"))
                                            .andExpect(status().isConflict()));
            client.setData().forPath(node, "0".getBytes());
            await().untilAsserted(
                            () ->
                                    http.perform(post(path).header("Idempotency-Key", "once"))
                                            .andExpect(status().isServiceUnavailable()));
        }

        var signers = Executors.newFixedThreadPool(8);
        try {
            Callable<String> checkin = () -> rewards.checkin(user);
            Set<String> receipts = new HashSet<>();
            for (var result : signers.invokeAll(Collections.nCopies(24, checkin)))
                receipts.add(result.get());
            assertEquals(1, receipts.size());
        } finally {
            signers.shutdownNow();
        }
        await().until(() -> wallets.balance(user) == 20);
        accounts.exchange(user, activity, "pay");
        await().until(() -> accounts.balance(user, 1).tickets() == 3);
        var request = new Request(user, 1, "same");
        assertEquals(1, new HashSet<>(parallel(Collections.nCopies(24, request))).size());
        jobs.publish();
        var sql = shards.sql(Shards.locate(user).db());
        await().until(() -> sql.queryForObject(
                "select count(*) from outbox where user_id=? and status='CONSUMED'", Integer.class, user) == 1);
        Event award =
                sql.queryForObject(
                        "select * from outbox where user_id=? and kind='AWARD' and status in ('SENT','CONSUMED')",
                        EventRowMapper::read,
                        user);
        assertTrue(sender.send(award).get(5, TimeUnit.SECONDS));
        await().during(Duration.ofMillis(500))
                .until(
                        () ->
                                wallets.balance(user) == 10 + award.amount()
                                && accounts.balance(user, 1).equals(new Accounts.Balance(2, 1, 1)));

        // Two tickets remain. Different keys must compete for them, not replay an old order.
        var pool = Executors.newFixedThreadPool(12);
        try {
            var calls = IntStream.range(0, 32).<Callable<Boolean>>mapToObj(i -> () -> {
                try {
                    draws.draw(new Request(user, 1, "compete-" + i));
                    return true;
                } catch (Failure refused) {
                    assertEquals("NO_TICKETS", refused.getMessage());
                    return false;
                }
            }).toList();
            int successes = 0;
            for (var result : pool.invokeAll(calls)) if (result.get()) successes++;
            assertEquals(2, successes);
            assertEquals(0, accounts.balance(user, 1).tickets());
            assertEquals(3, accounts.balance(user, 1).completed());
        } finally {
            pool.shutdownNow();
        }

        // Independent fixture: 64 users, one pool, ten finite units, unlimited fallback.
        long id = ThreadLocalRandom.current().nextLong(100000, 999999999);
        var db = shards.sql(0);
        db.update(
                "insert into activity select"
                    + " ?,opens_at,closes_at,point_cost,ticket_pack,daily_limit,monthly_limit,total_limit"
                    + " from activity where id=1",
                id);
        db.update("insert into activity_pool values(?,1,'BINARY')", id);
        db.update(
                "insert into pool_rule values(?,1,'BLACKLIST',0,null),(?,2,'DEFAULT',0,1)", id, id);
        db.update(
                "insert into activity_award values(?,?,3,10,10,1),(?,?,1,-1,-1,null)",
                id,
                id,
                -id,
                id);
        db.update(
                "insert into rule_node values(?,1,'STOCK',0,null,2),(?,2,'FALLBACK',?,null,null)",
                id,
                id,
                -id);
        db.update("insert into pool_award values(?,1,?,1)", id, id);
        redis.opsForValue().set(prefix + "left:" + id, "10");
        catalog.get(id);
        var users = IntStream.range(0, 64).mapToObj(i -> name + i).toList();
        for (String u : users) {
            var shard = shards.sql(Shards.locate(u).db());
            shard.update("insert into wallet values(?,0,false)", u);
            shard.update("insert into account values(?,?,1,0,0,CURRENT_DATE,0,'0000-00',0)", u, id);
        }
        long start = System.nanoTime();
        var results = parallel(users.stream().map(u -> new Request(u, id, "sale")).toList());
        System.out.printf(
                "SALE users=64 threads=16 elapsedMs=%d%n", (System.nanoTime() - start) / 1000000);
        assertEquals(10, results.stream().filter(r -> r.prize() == id).count());
        var first = results.stream().filter(r -> r.prize() == id).findFirst().orElseThrow();
        assertTrue(stock.reserve(id, first.orderId()));
        assertEquals(54, results.stream().filter(r -> r.prize() == -id).count());
        assertEquals("0", redis.opsForValue().get(prefix + "left:" + id));
        await().untilAsserted(
                        () -> {
                            sync.flush();
                            assertEquals(
                                    0,
                                    db.queryForObject(
                                            "select remaining from activity_award where id=?",
                                            Integer.class,
                                            id));
                        });
        assertEquals(
                10,
                db.queryForObject(
                        "select count(*) from stock_receipt where prize_id=?", Integer.class, id));
        jobs.publish();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> users.stream().allMatch(u -> wallets.balance(u) > 0));

        // Full RabbitMQ round trip for a daily-gated coupon, including a duplicate delivery.
        String buyer = name + "coupon";
        int left = db.queryForObject("select remaining from activity_award where id=202", Integer.class);
        redis.opsForValue().set(prefix + "left:202", Integer.toString(left));
        var deal = catalog.get(2);
        rewards.checkin(buyer);
        await().until(() -> wallets.balance(buyer) == 20);
        accounts.exchange(buyer, deal, "buy");
        await().until(() -> accounts.balance(buyer, 2).tickets() == 3);
        assertEquals(201, draws.draw(new Request(buyer, 2, "a")).prize());
        assertEquals(201, draws.draw(new Request(buyer, 2, "b")).prize());
        assertEquals(Integer.toString(left), redis.opsForValue().get(prefix + "left:202"));
        var coupon = draws.draw(new Request(buyer, 2, "c"));
        assertEquals(202, coupon.prize());
        jobs.publish();
        await().until(() -> accounts.award(buyer, 2, coupon.orderId()).status().equals("ISSUED"));
        var buyerDb = shards.sql(Shards.locate(buyer).db());
        Event grant = buyerDb.queryForObject("select * from outbox where event_id=?",
                EventRowMapper::read, "AWARD-" + coupon.orderId());
        assertTrue(sender.send(grant).get(5, TimeUnit.SECONDS));
        await().until(() -> wallets.balance(buyer) == 12);
        await().untilAsserted(() -> {
            sync.flush();
            assertEquals(left - 1, db.queryForObject(
                    "select remaining from activity_award where id=202", Integer.class));
        });
        assertEquals(1, buyerDb.queryForObject(
                "select count(*) from award_record where order_id=? and status='ISSUED'",
                Integer.class, coupon.orderId()));
    }

    List<Result> parallel(List<Request> requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            var futures =
                    pool.invokeAll(
                            requests.stream()
                                    .<Callable<Result>>map(r -> () -> draws.draw(r))
                                    .toList());
            List<Result> results = new ArrayList<>();
            for (var future : futures) results.add(future.get());
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
