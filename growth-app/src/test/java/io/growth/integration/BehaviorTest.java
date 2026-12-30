package io.growth.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.growth.activity.domain.Accounts;
import io.growth.activity.infrastructure.persistence.Catalog;
import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.datasource.Shards;
import io.growth.shared.exception.Failure;
import io.growth.wallet.application.PointsWallet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

@LocalPlatformTest
class BehaviorTest {
    @Autowired Accounts accounts;
    @Autowired BehaviorRewards rewards;
    @Autowired PointsWallet wallets;
    @Autowired Catalog catalog;
    @Autowired Shards shards;
    @Autowired MockMvc http;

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
        http.perform(get(path + "/wallet")).andExpect(jsonPath("$.points").value(20));
        assertEquals(1, db.queryForObject("select count(*) from ledger where user_id=? and activity_id is null",
                Integer.class, user));
        for (long id : List.of(1L, 2L)) accounts.exchange(user, catalog.get(id), "same");
        assertEquals(0, wallets.balance(user));
        assertEquals(3, accounts.balance(user, 1).tickets());
        assertEquals(3, accounts.balance(user, 2).tickets());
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
        assertEquals(90, wallets.balance(user));
    }

    @Test
    void duplicateConcurrentExchangeDebitsOnceWithoutMessaging() throws Exception {
        String user = "same-purchase";
        rewards.checkin(user);
        var campaign = catalog.get(1);
        var pool = Executors.newFixedThreadPool(8);
        try {
            Callable<String> exchange = () -> accounts.exchange(user, campaign, "same");
            Set<String> ids = new HashSet<>();
            for (var call : pool.invokeAll(Collections.nCopies(20, exchange))) ids.add(call.get());
            assertEquals(1, ids.size());
        } finally {
            pool.shutdownNow();
        }
        var db = shards.sql(Shards.locate(user).db());
        assertEquals(10, wallets.balance(user));
        assertEquals(3, accounts.balance(user, 1).tickets());
        assertEquals(3, db.queryForObject("select count(*) from ledger where user_id=?", Integer.class, user));
        assertEquals(0, db.queryForObject("select count(*) from outbox where user_id=?", Integer.class, user));
    }

    @Test
    void conflictingTicketReceiptRollsBackDebitAndAccountCreation() {
        String user = "rollback-pay";
        rewards.checkin(user);
        var db = shards.sql(Shards.locate(user).db());
        String id = "QUOTA-" + UUID.nameUUIDFromBytes((user + ":1:QUOTA:pay")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        db.update("insert into ledger values(?,?,1,'QUOTA',0,3,CURRENT_TIMESTAMP)", id, user);
        var campaign = catalog.get(1);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> accounts.exchange(user, campaign, "pay"));
        assertEquals(20, wallets.balance(user));
        assertEquals(0, db.queryForObject("select count(*) from account where user_id=?", Integer.class, user));
        assertEquals(0, db.queryForObject("select count(*) from ledger where event_id=?", Integer.class, "SPEND-" + id));
    }

    @Test
    void conflictingRebateReceiptRollsBackBehaviorRecord() {
        String user = "rollback-rebate";
        var db = shards.sql(Shards.locate(user).db());
        String id = "REBATE-" + UUID.nameUUIDFromBytes((user + ":SHARE:post")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        db.update("insert into ledger values(?,?,null,'REBATE',10,0,CURRENT_TIMESTAMP)", id, user);
        assertThrows(org.springframework.dao.DuplicateKeyException.class,
                () -> rewards.reward(user, "SHARE", "post"));
        assertEquals(0, db.queryForObject("select count(*) from behavior_record where event_id=?", Integer.class, id));
        assertEquals(0, db.queryForObject("select count(*) from wallet where user_id=?", Integer.class, user));
    }
}
