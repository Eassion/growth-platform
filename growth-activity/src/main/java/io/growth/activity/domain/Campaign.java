package io.growth.activity.domain;

import static io.growth.shared.exception.Failure.require;

import io.growth.award.domain.Reward;

import io.growth.activity.domain.rule.RuleContext;
import io.growth.activity.domain.rule.RuleNode;

import java.time.Instant;
import java.util.*;

public record Campaign(
        long id,
        Instant opens,
        Instant closes,
        int cost,
        int tickets,
        int daily,
        int monthly,
        int lifetime,
        List<Gate> chain,
        Map<Long, Lottery> pools,
        Map<Long, Prize> prizes) {
    public record Player(boolean blocked, long points) {}

    public record Prize(long id, String title, Reward reward, int stock, RuleNode root) {}

    public interface Gate {
        Long select(Player player);
    }

    public static Gate gate(String code, int threshold, Long pool) {
        return switch (code) {
            case "BLACKLIST" ->
                    player -> {
                        require(!player.blocked, "BLOCKED");
                        return null;
                    };
            case "MIN_POINTS" ->
                    player -> {
                        require(player.points >= threshold, "POINTS_REQUIRED");
                        return null;
                    };
            case "POINTS_POOL" -> player -> player.points >= threshold ? pool : null;
            case "DEFAULT" -> player -> pool;
            default -> throw new IllegalArgumentException(code);
        };
    }

    public long select(Player player, Instant now) {
        require(!now.isBefore(opens) && now.isBefore(closes), "CLOSED");
        for (Gate gate : chain) {
            Long pool = gate.select(player);
            if (pool != null) return pool;
        }
        throw new IllegalStateException("missing default pool");
    }

    public interface Stock extends RuleContext.StockReservation {
        void prepare(long prize, int count);

        List<String> due(int limit);

        void acknowledge(List<String> items);
    }
}
