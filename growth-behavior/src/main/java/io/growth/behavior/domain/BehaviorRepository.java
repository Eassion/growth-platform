package io.growth.behavior.domain;

import java.time.LocalDate;

public interface BehaviorRepository {
    record Rule(int points, boolean daily, int limit, boolean enabled) {}

    Rule rule(String code);
    boolean exists(String eventId);
    /** A null date counts all occurrences over the user's lifetime. */
    int count(String user, String code, LocalDate date);
    void insert(String id, String user, String code, LocalDate date);
}
