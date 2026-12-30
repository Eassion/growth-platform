package io.growth.activity.infrastructure.stock;

import io.growth.activity.domain.Campaign.Stock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
@ConditionalOnProperty(name = "growth.external", havingValue = "false")
public class LocalStock implements Stock {
    private final Map<Long, Integer> remaining = new HashMap<>();
    private final Map<String, Boolean> answers = new HashMap<>();
    private final Set<String> pending = new LinkedHashSet<>();

    public synchronized void prepare(long prize, int count) {
        remaining.putIfAbsent(prize, count);
    }

    public synchronized boolean reserve(long prize, String order) {
        return answers.computeIfAbsent(
                order,
                k -> {
                    if (remaining.get(prize) <= 0) return false;
                    remaining.merge(prize, -1, Integer::sum);
                    pending.add(prize + ":" + order);
                    return true;
                });
    }

    public synchronized List<String> due(int limit) {
        return pending.stream().limit(limit).toList();
    }

    public synchronized void acknowledge(List<String> items) {
        items.forEach(pending::remove);
    }
}
