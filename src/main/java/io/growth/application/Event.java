package io.growth.application;

import java.sql.*;
import java.util.concurrent.CompletableFuture;

public record Event(String id, String user, long activity, String kind, int amount) {
    public static Event read(ResultSet r, int index) throws SQLException {
        return new Event(
                r.getString("event_id"),
                r.getString("user_id"),
                r.getLong("activity_id"),
                r.getString("kind"),
                r.getInt("amount"));
    }

    public interface Publisher {
        /** True only after a positive, routable publisher confirmation. */
        CompletableFuture<Boolean> send(Event event) throws Exception;
    }
}
