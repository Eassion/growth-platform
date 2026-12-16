package io.growth.application;

import io.growth.domain.Campaign;
import io.growth.domain.Reward;
import io.growth.domain.DrawTemplate.Order;

import java.time.Instant;

/** User-sharded transaction boundaries. */
public interface Accounts {
    record Balance(long points, int tickets, int used, int completed) {}

    record Award(String orderId, long prize, String title, Reward.Type type, long value, String status) {}

    Award award(String user, long activity, String order);

    Balance balance(String user, long activity);

    String earn(String user, Campaign campaign, String request, boolean exchange);

    Order claim(String user, Campaign campaign, String request, Instant now);

    long finish(String user, long activity, String request, Order order, Campaign.Prize prize);

    void consume(String user, Event event);
}
