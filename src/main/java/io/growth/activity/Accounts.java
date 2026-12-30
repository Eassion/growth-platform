package io.growth.activity;

import io.growth.domain.Campaign;
import io.growth.domain.Reward;
import io.growth.domain.DrawTemplate.Order;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** User-sharded transaction boundaries. */
public interface Accounts {
    record Balance(int tickets, int used, int completed) {}

    record Award(String orderId, long prize, String title, Reward.Type type, long value, String status) {}

    Award award(String user, long activity, String order);

    record HistoryEntry(long activity, LocalDateTime createdAt, Award award) {}

    List<HistoryEntry> recentAwards(String user);

    Balance balance(String user, long activity);

    String exchange(String user, Campaign campaign, String request);

    Order claim(String user, Campaign campaign, String request, Instant now);

    long finish(String user, long activity, String request, Order order, Campaign.Prize prize);
}
