package io.growth.shared.event;

import java.util.concurrent.CompletableFuture;

public record Event(String id, String user, Long activity, String kind, int amount) {
    public interface Outbox {
        void enqueue(Event event);
    }

    public interface Publisher {
        /** True only after a positive, routable publisher confirmation. */
        CompletableFuture<Boolean> send(Event event) throws Exception;
    }
}
