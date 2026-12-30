package io.growth.activity.domain;

import io.growth.activity.domain.DrawTemplate.Order;
import io.growth.award.domain.Award;
import io.growth.award.domain.AwardRepository.HistoryEntry;

import java.time.Instant;
import java.util.List;

/** User-sharded transaction boundaries. */
public interface Accounts {
    record Balance(int tickets, int used, int completed) {}

    Award award(String user, long activity, String order);

    List<HistoryEntry> recentAwards(String user);

    Balance balance(String user, long activity);

    String exchange(String user, Campaign campaign, String request);

    Order claim(String user, Campaign campaign, String request, Instant now);

    long finish(String user, long activity, String request, Order order, Campaign.Prize prize);
}
