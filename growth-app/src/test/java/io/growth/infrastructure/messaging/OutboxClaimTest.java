package io.growth.infrastructure.messaging;

import static org.junit.jupiter.api.Assertions.*;

import io.growth.infrastructure.datasource.Shards;
import io.growth.shared.event.Event;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootTest(properties = {
        "growth.poll=3600000",
        "growth.jdbc=jdbc:h2:mem:claim_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE"
})
class OutboxClaimTest {
    @Autowired Shards shards;

    private JdbcTemplate insert(Event event) {
        var db = shards.sql(Shards.locate(event.user()).db());
        db.update("insert into outbox(event_id,user_id,activity_id,kind,amount) values(?,?,?,?,?)",
                event.id(), event.user(), event.activity(), event.kind(), event.amount());
        return db;
    }

    @Test
    void competingNotificationsAndPollerSendOnlyOnce() throws Exception {
        var event = new Event("AWARD-race", "race", 1L, "AWARD", 20);
        var db = insert(event);
        var sent = new ConcurrentLinkedQueue<Event>();
        var worker = new OutboxWorker(shards, e -> {
            sent.add(e);
            return CompletableFuture.completedFuture(true);
        });
        var pool = Executors.newFixedThreadPool(8);
        var start = new CyclicBarrier(8);
        try {
            var tasks = new Future<?>[8];
            for (int i = 0; i < tasks.length; i++) {
                boolean poll = i == 0;
                tasks[i] = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    if (poll) worker.publish();
                    else worker.publishOne(event);
                    return null;
                });
            }
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, sent.size());
        assertEquals(event, sent.peek());
        assertEquals(1, db.queryForObject(
                "select attempts from outbox where event_id=? and status='SENT'", Integer.class, event.id()));
    }

    @Test
    void repeatedNotificationCannotBypassBackoff() {
        var event = new Event("AWARD-backoff", "backoff", 1L, "AWARD", 5);
        var db = insert(event);
        var calls = new AtomicInteger();
        var worker = new OutboxWorker(shards, e -> {
            if (calls.incrementAndGet() == 1) {
                assertSame(event, e);
                return CompletableFuture.completedFuture(false);
            }
            return CompletableFuture.completedFuture(true);
        });
        worker.publishOne(event);
        worker.publishOne(event);
        assertEquals(1, calls.get());
        assertEquals(1, db.queryForObject(
                "select attempts from outbox where event_id=? and status='INIT'", Integer.class, event.id()));
        db.update("update outbox set retry_at=0 where event_id=?", event.id());
        worker.publish();
        assertEquals(2, calls.get());
        assertEquals(2, db.queryForObject(
                "select attempts from outbox where event_id=? and status='SENT'", Integer.class, event.id()));
    }
}
