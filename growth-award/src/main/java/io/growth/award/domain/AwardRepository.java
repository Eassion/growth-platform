package io.growth.award.domain;

import io.growth.shared.event.Event;

public interface AwardRepository {
    void save(String id, String user, long activity, String order, long prize, String title,
              Reward.Type type, long value);
    Award find(String user, long activity, String order);
    Award lock(Event event);
    boolean complete(String id, String status);
    void extendMembership(String user, long durationMillis);
    void recordTickets(Event event, int tickets);
    boolean addTickets(String user, Long activity, int tickets);
}
