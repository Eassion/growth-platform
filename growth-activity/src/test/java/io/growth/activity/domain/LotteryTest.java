package io.growth.activity.domain;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

class LotteryTest {
    @Test
    void exactDistribution() {
        var entries =
                List.of(new Lottery.Entry(1, 2), new Lottery.Entry(2, 1), new Lottery.Entry(4, 5));
        for (var algorithm : Lottery.Algorithm.values()) {
            var lottery = new Lottery(algorithm, entries);
            assertArrayEquals(
                    new long[] {1, 1, 2, 4, 4, 4, 4, 4},
                    IntStream.range(0, 8).mapToLong(lottery::at).toArray());
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lottery(Lottery.Algorithm.TABLE, List.of()));
    }
}
