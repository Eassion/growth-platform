package io.growth.infrastructure.datasource;

import io.growth.activity.infrastructure.stock.LocalStock;
import io.growth.activity.infrastructure.stock.StockSync;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StockSyncTest {
    private static class RecordingStock extends LocalStock {
        final List<List<String>> acknowledgements = new ArrayList<>();
        int reads;
        boolean failAck;
        long delayNanos;

        @Override
        public List<String> due(int limit) {
            reads++;
            return super.due(limit);
        }

        @Override
        public void acknowledge(List<String> items) {
            acknowledgements.add(List.copyOf(items));
            if (failAck) throw new IllegalStateException("lost acknowledgement");
            super.acknowledge(items);
            if (delayNanos > 0) java.util.concurrent.locks.LockSupport.parkNanos(delayNanos);
        }
    }

    @Test
    void stopsAtBatchBoundaryWhenTimeBudgetIsSpent() throws Exception {
        var shards = new Shards("jdbc:h2:mem:budget_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        try {
            var stock = new RecordingStock();
            stock.prepare(102, 2);
            stock.reserve(102, "one");
            stock.reserve(102, "two");
            stock.delayNanos = 10_000_000;
            new StockSync(stock, shards, 1, 8, 1).flush();
            assertEquals(1, stock.reads);
            assertEquals(List.of("102:two"), stock.due(10));
        } finally {
            shards.close();
        }
    }

    @Test
    void drainsFullBatchesWithinLimitAndRetriesLostAcknowledgement() throws Exception {
        var shards = new Shards("jdbc:h2:mem:drain_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        try {
            var stock = new RecordingStock();
            var sync = new StockSync(stock, shards, 2, 2, 60000);
            stock.prepare(102, 3);
            stock.prepare(103, 2);
            for (int i = 0; i < 5; i++) stock.reserve(102 + i % 2, "task" + i);

            stock.failAck = true;
            sync.flush();
            assertEquals(1, stock.reads);
            assertEquals(List.of("102:task0", "103:task1"), stock.acknowledgements.get(0));
            stock.failAck = false;
            sync.flush();
            assertEquals(3, stock.reads);
            assertEquals(stock.acknowledgements.get(0), stock.acknowledgements.get(1));
            assertEquals(List.of("102:task2", "103:task3"), stock.acknowledgements.get(2));
            sync.flush();
            assertEquals(4, stock.reads);
            assertEquals(List.of("102:task4"), stock.acknowledgements.get(3));
            assertTrue(stock.due(10).isEmpty());
            var db = shards.sql(0);
            assertEquals(5, db.queryForObject("select count(*) from stock_receipt", Integer.class));
            assertEquals(505, db.queryForObject(
                    "select sum(remaining) from activity_award where id in (102,103)", Integer.class));
            assertThrows(IllegalArgumentException.class, () -> new StockSync(stock, shards, 0, 1, 1));
            assertThrows(IllegalArgumentException.class, () -> new StockSync(stock, shards, 1, 0, 1));
            assertThrows(IllegalArgumentException.class, () -> new StockSync(stock, shards, 1, 1, 0));
        } finally {
            shards.close();
        }
    }

    @Test
    void aggregateOnlyNewReceiptsAndRollbackEachPrizeIndependently() throws Exception {
        var shards = new Shards("jdbc:h2:mem:stock_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        try {
            var db = shards.sql(0);
            var stock = new RecordingStock();
            var sync = new StockSync(stock, shards, 5, 8, 1000);
            stock.prepare(102, 3);
            stock.prepare(103, 2);
            db.update("update activity_award set remaining=1 where id=103");
            db.update("insert into stock_receipt values('old',102,CURRENT_TIMESTAMP)");
            stock.reserve(103, "a");
            stock.reserve(103, "b");
            stock.reserve(102, "old");
            stock.reserve(102, "c");
            stock.reserve(102, "d");

            sync.flush();
            assertEquals(1, stock.reads);
            assertEquals(List.of(List.of("102:old", "102:c", "102:d")), stock.acknowledgements);
            String remaining = "select remaining from activity_award where id=?";
            String receipts = "select count(*) from stock_receipt";
            assertEquals(498, db.queryForObject(remaining, Integer.class, 102));
            assertEquals(1, db.queryForObject(remaining, Integer.class, 103));
            assertEquals(3, db.queryForObject(receipts, Integer.class));
            assertEquals(2, stock.due(10).size());

            db.update("update activity_award set remaining=2 where id=103");
            sync.flush();
            assertTrue(stock.due(10).isEmpty());
            assertEquals(0, db.queryForObject(remaining, Integer.class, 103));
            assertEquals(5, db.queryForObject(receipts, Integer.class));

            var replay = new LocalStock();
            replay.prepare(103, 2);
            replay.reserve(103, "a");
            replay.reserve(103, "b");
            new StockSync(replay, shards, 5, 8, 1000).flush();
            assertTrue(replay.due(10).isEmpty());
            assertEquals(0, db.queryForObject(remaining, Integer.class, 103));
        } finally {
            shards.close();
        }
    }
}
