package io.growth.infra;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StockSyncTest {
    @Test
    void aggregateOnlyNewReceiptsAndRollbackEachPrizeIndependently() throws Exception {
        var shards = new Shards("jdbc:h2:mem:stock_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", true);
        try {
            var db = shards.sql(0);
            var stock = new LocalStock();
            var sync = new StockSync(stock, shards);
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
            String remaining = "select remaining from activity_award where id=?";
            String receipts = "select count(*) from stock_receipt";
            assertEquals(498, db.queryForObject(remaining, Integer.class, 102));
            assertEquals(1, db.queryForObject(remaining, Integer.class, 103));
            assertEquals(3, db.queryForObject(receipts, Integer.class));
            assertEquals(2, stock.due().size());

            db.update("update activity_award set remaining=2 where id=103");
            sync.flush();
            assertTrue(stock.due().isEmpty());
            assertEquals(0, db.queryForObject(remaining, Integer.class, 103));
            assertEquals(5, db.queryForObject(receipts, Integer.class));

            var replay = new LocalStock();
            replay.prepare(103, 2);
            replay.reserve(103, "a");
            replay.reserve(103, "b");
            new StockSync(replay, shards).flush();
            assertTrue(replay.due().isEmpty());
            assertEquals(0, db.queryForObject(remaining, Integer.class, 103));
        } finally {
            shards.close();
        }
    }
}
