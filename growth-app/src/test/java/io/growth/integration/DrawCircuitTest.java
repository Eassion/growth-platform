package io.growth.integration;

import static io.github.resilience4j.circuitbreaker.CircuitBreaker.State.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.growth.activity.application.DrawService;
import io.growth.activity.domain.DrawTemplate.Result;
import io.growth.award.domain.Reward;
import io.growth.infrastructure.ratelimit.Traffic;
import io.growth.shared.exception.Failure;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@SpringBootTest(properties = {
        "growth.jdbc=jdbc:h2:mem:breaker_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "growth.draw-breaker.open-duration=1s"
})
@AutoConfigureMockMvc
class DrawCircuitTest {
    private static final String BASE = "/activities/1/users/breaker";
    private static final Result PRIZE = new Result("order", 10, 101, "one", Reward.Type.CREDIT);
    @Autowired MockMvc http;
    @Autowired Traffic traffic;
    @Autowired CircuitBreaker breaker;
    @MockitoBean DrawService draws;

    @BeforeEach
    void allowTestTraffic() {
        traffic.configure(100000);
    }

    @AfterEach
    void resetCircuit() {
        breaker.reset();
    }

    private ResultActions draw() throws Exception {
        return http.perform(post(BASE + "/draw").header("Idempotency-Key", "test"));
    }

    @Test
    void systemFailuresOpenOnlyDrawAndSuccessfulProbesRestoreIt() throws Exception {
        when(draws.draw(any())).thenReturn(PRIZE);
        for (int n = 0; n < 10; n++) draw().andExpect(status().isOk());
        doThrow(new IllegalStateException("stock unavailable")).when(draws).draw(any());
        for (int n = 0; n < 10; n++) {
            assertEquals(CLOSED, breaker.getState());
            var error = assertThrows(ServletException.class, this::draw);
            assertInstanceOf(IllegalStateException.class, error.getCause());
        }
        assertEquals(OPEN, breaker.getState());
        assertEquals(50f, breaker.getMetrics().getFailureRate());
        draw().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CIRCUIT_OPEN"));
        verify(draws, times(20)).draw(any());
        http.perform(post("/users/breaker/checkin")).andExpect(status().isOk());
        http.perform(post(BASE + "/exchange").header("Idempotency-Key", "purchase")).andExpect(status().isOk());
        http.perform(get(BASE)).andExpect(jsonPath("$.tickets").value(3));

        doReturn(PRIZE).when(draws).draw(any());
        await().atMost(Duration.ofSeconds(5)).until(() -> breaker.getState() == HALF_OPEN);
        for (int i = 0; i < 5; i++) {
            assertEquals(HALF_OPEN, breaker.getState());
            draw().andExpect(status().isOk());
        }
        assertEquals(CLOSED, breaker.getState());
    }

    @Test
    void businessRejectionsManualShutdownAndRateLimitDoNotAffectStatistics() throws Exception {
        when(draws.draw(any())).thenThrow(new Failure("NO_TICKETS"));
        for (int i = 0; i < 22; i++) draw().andExpect(status().isConflict());
        traffic.configure(0);
        draw().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DEGRADED"));
        traffic.configure(1);
        draw().andExpect(status().isConflict());
        draw().andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        assertEquals(CLOSED, breaker.getState());
        assertEquals(0, breaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test
    void slowCallsOpenCircuitAndUnhealthyProbesReopenIt() throws Exception {
        // Supply durations directly to avoid timing 20 real network calls.
        for (int i = 0; i < 20; i++) breaker.onSuccess(i < 12 ? 501 : 1, TimeUnit.MILLISECONDS);
        assertEquals(OPEN, breaker.getState());
        assertEquals(60f, breaker.getMetrics().getSlowCallRate());
        breaker.transitionToHalfOpenState();
        when(draws.draw(any())).thenThrow(new IllegalStateException("still unavailable"));
        for (int i = 0; i < 5; i++) assertThrows(ServletException.class, this::draw);
        assertEquals(OPEN, breaker.getState());
        draw().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CIRCUIT_OPEN"));
    }
}
