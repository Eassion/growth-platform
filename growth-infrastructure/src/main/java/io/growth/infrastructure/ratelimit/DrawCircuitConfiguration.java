package io.growth.infrastructure.ratelimit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.growth.shared.exception.Failure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
class DrawCircuitConfiguration {
    private static final Logger log = LoggerFactory.getLogger(DrawCircuitConfiguration.class);

    @Bean
    CircuitBreaker drawCircuitBreaker(
            @Value("${growth.draw-breaker.window-seconds:10}") int windowSeconds,
            @Value("${growth.draw-breaker.minimum-calls:20}") int minimumCalls,
            @Value("${growth.draw-breaker.failure-percent:50}") float failurePercent,
            @Value("${growth.draw-breaker.slow-duration:500ms}") Duration slowDuration,
            @Value("${growth.draw-breaker.slow-percent:60}") float slowPercent,
            @Value("${growth.draw-breaker.open-duration:10s}") Duration openDuration,
            @Value("${growth.draw-breaker.probe-calls:5}") int probeCalls) {
        var config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.TIME_BASED)
                .slidingWindowSize(windowSeconds)
                .minimumNumberOfCalls(minimumCalls)
                .failureRateThreshold(failurePercent)
                .slowCallDurationThreshold(slowDuration)
                .slowCallRateThreshold(slowPercent)
                .waitDurationInOpenState(openDuration)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .permittedNumberOfCallsInHalfOpenState(probeCalls)
                .ignoreExceptions(Failure.class)
                .build();
        var breaker = CircuitBreaker.of("draw", config);
        breaker.getEventPublisher().onStateTransition(event ->
                log.info("Draw circuit transition {}", event.getStateTransition()));
        return breaker;
    }
}
