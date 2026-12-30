package io.growth.infrastructure.messaging;

import io.growth.shared.event.Event;

import java.sql.ResultSet;
import java.sql.SQLException;

public final class EventRowMapper {
    private EventRowMapper() {}

    public static Event read(ResultSet r, int index) throws SQLException {
        return new Event(
                r.getString("event_id"),
                r.getString("user_id"),
                r.getObject("activity_id", Long.class),
                r.getString("kind"),
                r.getInt("amount"));
    }
}
