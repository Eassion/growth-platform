package io.growth.activity.domain;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Exact integer weights. Both samplers map a given ticket to the same prize. */
public final class Lottery {
    public record Entry(long prize, int weight) {}

    public enum Algorithm {
        TABLE,
        BINARY
    }

    private final int[] ends;
    private final long[] prizes;
    private final long[] lookup;
    private final int total;

    public Lottery(Algorithm algorithm, List<Entry> entries) {
        ends = new int[entries.size()];
        prizes = new long[entries.size()];
        int sum = 0;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.weight <= 0) throw new IllegalArgumentException("non-positive weight");
            ends[i] = sum = Math.addExact(sum, entry.weight);
            prizes[i] = entry.prize;
        }
        if (sum == 0) throw new IllegalArgumentException("empty pool");
        total = sum;
        if (algorithm == Algorithm.TABLE) {
            if (sum > 100_000) throw new IllegalArgumentException("use BINARY for large weights");
            lookup = new long[sum];
            for (int i = 0; i < ends.length; i++)
                Arrays.fill(lookup, i == 0 ? 0 : ends[i - 1], ends[i], prizes[i]);
        } else lookup = null;
    }

    public long draw() {
        return at(ThreadLocalRandom.current().nextInt(total));
    }

    public long at(int ticket) {
        Objects.checkIndex(ticket, total);
        if (lookup != null) return lookup[ticket];
        int index = Arrays.binarySearch(ends, ticket + 1);
        return prizes[index >= 0 ? index : -index - 1];
    }
}
