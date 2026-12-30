package io.growth.award.domain;

import java.util.concurrent.ThreadLocalRandom;

/** Value is an amount, ticket count, duration in days, coupon template ID or SKU ID. */
public record Reward(Type type, long min, long max) {
    public enum Type { CREDIT, TICKET, COUPON, MEMBER, PHYSICAL }

    public Reward {
        if (type == null || min <= 0 || max < min || (type != Type.CREDIT && min != max))
            throw new IllegalArgumentException("invalid reward range");
        if ((type == Type.CREDIT || type == Type.TICKET) && max > Integer.MAX_VALUE)
            throw new IllegalArgumentException("amount too large");
        if (type == Type.MEMBER && max > 36500)
            throw new IllegalArgumentException("membership duration too large");
    }

    public long resolve() {
        return min == max ? min : ThreadLocalRandom.current().nextLong(min, max + 1);
    }
}
