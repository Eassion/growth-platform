package io.growth.infrastructure.messaging;

import io.growth.shared.event.Event;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.*;

@Component
@ConditionalOnProperty(name = "growth.outbox.immediate", matchIfMissing = true)
public class ImmediateDelivery {
    private static final Logger log = LoggerFactory.getLogger(ImmediateDelivery.class);
    private final OutboxWorker worker;
    private final ExecutorService executor = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(512), new ThreadPoolExecutor.AbortPolicy());

    public ImmediateDelivery(OutboxWorker worker) {
        this.worker = worker;
    }

    @TransactionalEventListener
    public void afterCommit(Event event) {
        try {
            executor.execute(() -> {
                try {
                    worker.publishOne(event);
                } catch (RuntimeException e) {
                    log.warn("Deferred outbox event {}", event.id(), e);
                }
            });
        } catch (RejectedExecutionException busy) {
            log.warn("Outbox executor full, poller will claim {}", event.id());
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
