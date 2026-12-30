package io.growth.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.growth.behavior.application.BehaviorRewards;
import io.growth.infrastructure.ratelimit.Traffic;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

@LocalPlatformTest
class HttpTest {
    @Autowired BehaviorRewards rewards;
    @Autowired MockMvc http;
    @Autowired Traffic traffic;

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

    @Test
    void validatesIdsAndPreservesErrorResponses() throws Exception {
        http.perform(get("/users/INVALID/wallet"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        http.perform(post("/activities/999/users/test/exchange").header("Idempotency-Key", "key"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACTIVITY_NOT_FOUND"));
    }

    @Test
    void exchangeDrawAndAwardContract() throws Exception {
        String path = "/activities/1/users/contract";
        rewards.checkin("contract");
        http.perform(post(path + "/exchange").header("Idempotency-Key", "purchase"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.event").isString());
        http.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.tickets").value(3));
        String json = http.perform(post(path + "/draw").header("Idempotency-Key", "first"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderId").isString())
                .andReturn().getResponse().getContentAsString();
        String order = com.jayway.jsonpath.JsonPath.read(json, "$.orderId");
        http.perform(get(path + "/awards/" + order))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderId").value(order));
    }
}
