package io.growth.infrastructure.ratelimit;

import com.google.common.util.concurrent.RateLimiter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.growth.shared.exception.Failure;
import jakarta.annotation.PreDestroy;
import org.apache.curator.framework.*;
import org.apache.curator.framework.recipes.cache.*;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Aspect
@Component
public class Traffic {
    private static final Logger log = LoggerFactory.getLogger(Traffic.class);
    private final CircuitBreaker drawCircuitBreaker;
    private volatile RateLimiter limiter;
    private CuratorFramework client;
    private CuratorCache cache;

    public Traffic(
            @Value("${growth.zk}") String address,
            @Value("${growth.namespace}") String name,
            @Value("${growth.qps}") int qps,
            CircuitBreaker drawCircuitBreaker) {
        this.drawCircuitBreaker = drawCircuitBreaker;
        if (address.isBlank()) {
            configure(qps);
            return;
        }
        client = CuratorFrameworkFactory.newClient(address, new ExponentialBackoffRetry(500, 5));
        String path = "/" + name + "/draw-qps";
        client.start();
        cache = CuratorCache.build(client, path);
        cache.listenable()
                .addListener(
                        (type, old, current) -> {
                            if (current == null) {
                                configure(0);
                                return;
                            }
                            if (!path.equals(current.getPath())) return;
                            try {
                                configure(
                                        Integer.parseInt(
                                                new String(
                                                                current.getData(),
                                                                StandardCharsets.UTF_8)
                                                        .trim()));
                            } catch (IllegalArgumentException e) {
                                log.warn("ignored invalid draw-qps");
                            }
                        });
        cache.start();
    }

    public void configure(int value) {
        if (value < 0 || value > 100000) throw new IllegalArgumentException("draw-qps");
        limiter = value == 0 ? null : RateLimiter.create(value);
    }

    @Around("@annotation(io.growth.infrastructure.ratelimit.TrafficGuard)")
    public Object guard(ProceedingJoinPoint join) throws Throwable {
        RateLimiter current = limiter;
        Failure.require(current != null, "DEGRADED");
        Failure.require(current.tryAcquire(), "RATE_LIMITED");
        // Manual shutdown and rate-limit rejections must not affect circuit statistics.
        try {
            return drawCircuitBreaker.executeCheckedSupplier(join::proceed);
        } catch (CallNotPermittedException open) {
            throw new Failure("CIRCUIT_OPEN");
        }
    }

    @PreDestroy
    void close() {
        if (cache != null) cache.close();
        if (client != null) client.close();
    }
}
