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
    private final int divisor;

    public Lottery(Algorithm algorithm, List<Entry> entries) {
        boolean table = algorithm == Algorithm.TABLE;
        ends = table ? null : new int[entries.size()];
        prizes = table ? null : new long[entries.size()];
        int sum = 0;
        int common = 0;
        int i = 0;
        for (Entry entry : entries) {
            if (entry.weight <= 0) throw new IllegalArgumentException("non-positive weight");
            sum = Math.addExact(sum, entry.weight);
            if (table) {
                if (common != 1) common = gcd(common, entry.weight);
            } else {
                ends[i] = sum;
                prizes[i++] = entry.prize;
            }
        }
        if (sum == 0) throw new IllegalArgumentException("empty pool");
        total = sum;
        divisor = table ? common : 1;
        if (table) {
            int size = sum / divisor;
            if (size > 100_000) throw new IllegalArgumentException("use BINARY for large weights");
            lookup = new long[size];
            int start = 0;
            for (Entry entry : entries) {
                int end = start + entry.weight / divisor;
                Arrays.fill(lookup, start, end, entry.prize);
                start = end;
            }
        } else lookup = null;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int remainder = a % b;
            a = b;
            b = remainder;
        }
        return a;
    }

    public long draw() {
        // Sample compressed slots directly. Only explicit original tickets need division.
        if (lookup != null) return lookup[ThreadLocalRandom.current().nextInt(lookup.length)];
        return at(ThreadLocalRandom.current().nextInt(total));
    }

    public long at(int ticket) {
        Objects.checkIndex(ticket, total);
        if (lookup != null) return lookup[ticket / divisor];
        int index = Arrays.binarySearch(ends, ticket + 1);
        return prizes[index >= 0 ? index : -index - 1];
    }
}
