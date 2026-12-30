package io.growth.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.growth.infrastructure.messaging.OutboxWorker;
import io.growth.infrastructure.datasource.Shards;
import io.growth.infrastructure.messaging.EventLog;
import io.growth.infrastructure.messaging.EventRowMapper;
import io.growth.shared.event.Event;
import io.growth.shared.exception.Failure;
import io.growth.wallet.application.PointsWallet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;
import java.util.concurrent.*;

@LocalPlatformTest
class MessagingTest {
    // Seed an unprocessed pre-migration event. New check-ins no longer use the queue.
    private String legacy(String user) {
        var sql = shards.sql(Shards.locate(user).db());
        sql.update("insert into wallet values(?,0,false)", user);
        String id = "REBATE-" + user;
        sql.update("insert into outbox(event_id,user_id,kind,amount) values(?,?,'REBATE',20)", id, user);
        return id;
    }
    @Autowired PointsWallet wallets;
    @Autowired EventLog events;
    @Autowired OutboxWorker recovery;
    @Autowired Shards shards;

    @Test
    void onlyConfirmedEventsLeaveTheRetryQueue() {
        recovery.publish();
        String ok = legacy("ack0");
        legacy("ack1");
        String missing = legacy("ack2");
        var worker = new OutboxWorker(shards, event -> {
            if (event.id().equals(missing))
                return CompletableFuture.failedFuture(new TimeoutException("lost confirm"));
            return CompletableFuture.completedFuture(event.id().equals(ok));
        });
        worker.publish();
        for (String user : List.of("ack0", "ack1", "ack2")) {
            var sql = shards.sql(Shards.locate(user).db());
            assertEquals(user.equals("ack0"), sql.queryForObject(
                    "select status='SENT' from outbox where user_id=?", Boolean.class, user));
            sql.update("update outbox set retry_at=0 where user_id=?", user);
        }
        recovery.publish();
        assertEquals(20, wallets.balance("ack0"));
        assertEquals(20, wallets.balance("ack1"));
        assertEquals(20, wallets.balance("ack2"));
    }

    @Test
    void publisherWaitsOutsideTransactionAndOtherWorkersSkipLeasedEvents() throws Exception {
        recovery.publish();
        String id = legacy("leased");
        var sent = new CountDownLatch(1);
        var ack = new CompletableFuture<Boolean>();
        var first = new OutboxWorker(shards, event -> {
            assertEquals(id, event.id());
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive());
            sent.countDown();
            return ack;
        });
        var job = CompletableFuture.runAsync(first::publish);
        try {
            assertTrue(sent.await(3, TimeUnit.SECONDS));
            new OutboxWorker(shards, event -> fail("event already leased")).publish();
        } finally {
            ack.complete(true);
            job.get(5, TimeUnit.SECONDS);
        }
        var sql = shards.sql(Shards.locate("leased").db());
        assertEquals(1, sql.queryForObject(
                "select attempts from outbox where event_id=? and status='SENT'", Integer.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.publish();
    }

    @Test
    void duplicateConsumerCallsCreditOnceAndMissingAccountRollsBack() throws Exception {
        String user = "delivery";
        var sql = shards.sql(Shards.locate(user).db());
        String id = legacy(user);
        Event event = sql.queryForObject("select * from outbox where event_id=?", EventRowMapper::read, id);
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
        String id = legacy(user);
        var down =
                new OutboxWorker(
                        shards,
                        e -> {
                            throw new java.io.IOException("broker offline");
                        });
        down.publish();
        assertEquals(0, wallets.balance(user));
        assertEquals(
                1,
                sql.queryForObject(
                        "select attempts from outbox where event_id=?", Integer.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        new OutboxWorker(shards, e -> CompletableFuture.completedFuture(true)).publish();
        assertTrue(
                sql.queryForObject("select status='SENT' from outbox where event_id=?", Boolean.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.publish();
        assertEquals(20, wallets.balance(user));
        assertEquals(
                3,
                sql.queryForObject(
                        "select attempts from outbox where event_id=?", Integer.class, id));
    }

    @Test
    void expiredLeaseCannotOverwriteNewerConfirmation() throws Exception {
        String user = "late-ack";
        var db = shards.sql(Shards.locate(user).db());
        String id = legacy(user);
        var started = new CountDownLatch(1);
        var stale = new CompletableFuture<Boolean>();
        var first = new OutboxWorker(shards, e -> {
            started.countDown();
            return stale;
        });
        var task = CompletableFuture.runAsync(first::publish);
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            db.update("update outbox set retry_at=0 where event_id=?", id);
            new OutboxWorker(shards, e -> CompletableFuture.completedFuture(true)).publish();
        } finally {
            stale.complete(false);
            task.get(5, TimeUnit.SECONDS);
        }
        assertEquals("SENT", db.queryForObject("select status from outbox where event_id=?", String.class, id));
        db.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.publish();
        assertEquals(20, wallets.balance(user));
    }

    @Test
    void exhaustedEventIsIsolatedUntilManualReplay() {
        String user = "exhausted";
        var sql = shards.sql(Shards.locate(user).db());
        String id = legacy(user);
        Event event = sql.queryForObject("select * from outbox where event_id=?", EventRowMapper::read, id);
        var down = new OutboxWorker(shards, e -> CompletableFuture.completedFuture(false));
        for (int attempt = 1; attempt <= 6; attempt++) {
            sql.update("update outbox set retry_at=0 where event_id=?", id);
            down.publish();
            assertEquals(attempt, sql.queryForObject("select attempts from outbox where event_id=?", Integer.class, id));
            if (attempt < 6) assertTrue(sql.queryForObject(
                    "select retry_at from outbox where event_id=?", Long.class, id) > System.currentTimeMillis());
        }
        recovery.publish();
        events.consume(user, event);
        assertEquals(0, wallets.balance(user));
        assertEquals("FAILED", sql.queryForObject("select status from outbox where event_id=?", String.class, id));
        sql.update("update outbox set status='INIT',attempts=0,retry_at=0 where event_id=? and status='FAILED'", id);
        recovery.publish();
        assertEquals(20, wallets.balance(user));
    }

    @Test
    void expiredLeaseIsReclaimedAndLastMissingReceiptIsIsolated() {
        String id = legacy("stalelease");
        var sql = shards.sql(Shards.locate("stalelease").db());
        sql.update("update outbox set status='SENDING',attempts=5,retry_at=0 where event_id=?", id);
        var lost = new OutboxWorker(shards, e -> CompletableFuture.completedFuture(true));
        lost.publish();
        assertEquals("SENT", sql.queryForObject("select status from outbox where event_id=?", String.class, id));
        sql.update("update outbox set retry_at=0 where event_id=?", id);
        recovery.publish();
        assertEquals("FAILED", sql.queryForObject("select status from outbox where event_id=?", String.class, id));
        assertEquals(0, wallets.balance("stalelease"));
    }
}
