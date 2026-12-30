package io.growth.activity.domain;

import static io.growth.shared.exception.Failure.require;

import io.growth.award.domain.Reward;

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

    public record Prize(long id, String title, Reward reward, int stock, Node root) {}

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

    public interface Stock {
        void prepare(long prize, int count);

        boolean reserve(long prize, String order);

        List<String> due();

        void acknowledge(String order);
    }

    public record Decision(long candidate, int completed, int dayDrawNo, String order, Stock stock) {}

    public sealed interface Node permits Unlock, Reserve, Consolation {
        long decide(Decision ctx);
    }

    public record Unlock(int minimum, boolean daily, Node pass, Node fail) implements Node {
        public Unlock {
            if (minimum < 1) throw new IllegalArgumentException("invalid unlock threshold");
        }
        public long decide(Decision ctx) {
            int count = daily ? ctx.dayDrawNo : ctx.completed;
            return (count >= minimum ? pass : fail).decide(ctx);
        }
    }

    public record Reserve(Node empty) implements Node {
        public long decide(Decision ctx) {
            return ctx.stock.reserve(ctx.candidate, ctx.order) ? ctx.candidate : empty.decide(ctx);
        }
    }

    // Leaves may only grant an unlimited, explicitly configured credits prize.
    public record Consolation(long prize) implements Node {
        public long decide(Decision ctx) {
            return prize;
        }
    }
}
