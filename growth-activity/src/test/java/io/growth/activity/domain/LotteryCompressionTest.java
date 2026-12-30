package io.growth.activity.domain;

import io.growth.activity.domain.Lottery.Entry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.growth.activity.domain.Lottery.Algorithm.*;
import static org.junit.jupiter.api.Assertions.*;

class LotteryCompressionTest {
    @Test
    void compressionPreservesEveryOriginalTicket() {
        for (int[] weights : List.of(new int[]{55, 25, 15, 5}, new int[]{95, 5},
                new int[]{6, 10, 15}, new int[]{42, 42, 42}, new int[]{36, 54, 12})) {
            List<Entry> entries = java.util.stream.IntStream.range(0, weights.length)
                    .mapToObj(i -> new Entry(301 + i, weights[i])).toList();
            var table = new Lottery(TABLE, entries);
            var binary = new Lottery(BINARY, entries);
            int ticket = 0;
            for (Entry entry : entries) {
                for (int j = 0; j < entry.weight(); j++, ticket++) {
                    assertEquals(entry.prize(), table.at(ticket));
                    assertEquals(binary.at(ticket), table.at(ticket));
                }
            }
            int end = ticket;
            assertThrows(IndexOutOfBoundsException.class, () -> table.at(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> table.at(end));
        }
    }

    @Test
    void tableLimitAppliesToCompressedSlots() {
        var table = new Lottery(TABLE, List.of(new Entry(11, 20), new Entry(12, 1_999_980)));
        assertEquals(11, table.at(19));
        assertEquals(12, table.at(20));
        assertEquals(12, table.at(1_999_999));
        assertThrows(IllegalArgumentException.class, () -> new Lottery(TABLE,
                List.of(new Entry(11, 20), new Entry(12, 2_000_000))));
        var single = new Lottery(TABLE, List.of(new Entry(42, Integer.MAX_VALUE)));
        assertEquals(42, single.at(Integer.MAX_VALUE - 1));
        assertEquals(42, single.draw());
    }

    @Test
    void rejectsInvalidWeightsAndOriginalTicketOverflow() {
        for (var algorithm : Lottery.Algorithm.values()) {
            assertThrows(IllegalArgumentException.class, () -> new Lottery(algorithm, List.of()));
            for (int weight : new int[]{0, -1})
                assertThrows(IllegalArgumentException.class, () -> new Lottery(algorithm,
                        List.of(new Entry(1, 2), new Entry(2, weight))));
            assertThrows(ArithmeticException.class, () -> new Lottery(algorithm,
                    List.of(new Entry(1, Integer.MAX_VALUE), new Entry(2, 1))));
        }
    }
}
