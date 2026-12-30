package io.growth.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.rule.RuleContext;
import io.growth.activity.domain.Accounts;
import io.growth.activity.domain.Campaign;
import io.growth.activity.domain.DrawTemplate.*;
import io.growth.infrastructure.messaging.OutboxWorker;
import io.growth.activity.infrastructure.persistence.Catalog;
import io.growth.activity.infrastructure.stock.LocalStock;
import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.datasource.Shards;
import io.growth.infrastructure.messaging.EventLog;
import io.growth.infrastructure.messaging.EventRowMapper;
import io.growth.shared.event.Event;
import io.growth.wallet.application.PointsWallet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.time.*;
import java.util.*;

@LocalPlatformTest
class AwardTest {
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired EventLog events;
    @Autowired Catalog catalog;
    @Autowired OutboxWorker recovery;
    @Autowired DrawService draws;
    @Autowired Shards shards;
    @Autowired MockMvc http;

    @Test
    void playerQueriesAreScopedToTheCurrentUser() throws Exception {
        String user = "arcade";
        String path = "/users/" + user;
        http.perform(get(path + "/checkin")).andExpect(jsonPath("$.checkedIn").value(false));
        rewards.checkin(user);
        http.perform(get(path + "/checkin")).andExpect(jsonPath("$.checkedIn").value(true));
        accounts.exchange(user, catalog.get(3), "pack");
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
    void dailyUnlockUsesThePersistedOrdinalEvenOnRecovery() throws Exception {
        String user = "daily";
        Campaign campaign = catalog.get(2);
        rewards.checkin(user);
        accounts.exchange(user, campaign, "pack");
        accounts.exchange(user, campaign, "extra");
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
            accounts.exchange(user, campaign, "pay");
            var order = draws.draw(new Request(user,id,"draw"));
            var pending = accounts.award(user,id,order.orderId());
            assertEquals("PENDING",pending.status());
            recovery.publish();
            var sql = shards.sql(Shards.locate(user).db());
            Event event = sql.queryForObject("select * from outbox where event_id=?",
                    EventRowMapper::read,"AWARD-"+order.orderId());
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
            recovery.publish();
            assertTrue(sql.queryForObject("select status='CONSUMED' from outbox where event_id=?",Boolean.class,event.id()));
        }
    }
}
