package io.growth.integration;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.Accounts;
import io.growth.activity.domain.DrawTemplate.Request;
import io.growth.activity.infrastructure.persistence.Catalog;
import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.datasource.Shards;
import io.growth.infrastructure.messaging.*;
import io.growth.shared.event.Event;
import io.growth.wallet.application.PointsWallet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;

@SpringBootTest(properties = {
        "growth.poll=3600000",
        "growth.jdbc=jdbc:h2:mem:fast_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE"
})
class ImmediateDeliveryTest {
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired Catalog catalog;
    @Autowired DrawService draws;
    @Autowired Shards shards;
    @Autowired OutboxMaintenance maintenance;
    @Autowired EventLog events;

    @Test
    void awardArrivesWithoutPollingAndArchivedReplayIsHarmless() {
        String user = "fastaward";
        var db = shards.sql(Shards.locate(user).db());
        rewards.checkin(user);
        accounts.exchange(user, catalog.get(2), "purchase");
        assertEquals(10, wallets.balance(user));
        assertEquals(3, accounts.balance(user, 2).tickets());
        assertEquals(0, db.queryForObject("select count(*) from outbox", Integer.class));

        var result = draws.draw(new Request(user, 2, "first"));
        String id = "AWARD-" + result.orderId();
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                assertEquals("CONSUMED", db.queryForObject(
                        "select status from outbox where event_id=?", String.class, id)));
        assertEquals(11, wallets.balance(user));
        Event event = db.queryForObject("select * from outbox where event_id=?", EventRowMapper::read, id);
        maintenance.archive();
        assertEquals(1, db.queryForObject("select attempts from outbox where event_id=?", Integer.class, id));
        db.update("update outbox set consumed_at='2020-01-01' where event_id=?", id);
        maintenance.archive();
        assertEquals(0, db.queryForObject("select count(*) from outbox where event_id=?", Integer.class, id));
        assertEquals(1, db.queryForObject("select count(*) from outbox_archive where event_id=?", Integer.class, id));
        events.consume(user, event);
        assertEquals(11, wallets.balance(user));
    }
}
