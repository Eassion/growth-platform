package io.growth.activity.infrastructure.stock;

import io.growth.activity.domain.Campaign.Stock;
import io.growth.infrastructure.datasource.Shards;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Component
public class StockSync {
    private final Stock stock;
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final int batchSize;
    private final int maxBatches;
    private final long budgetNanos;
    private static final Logger log = LoggerFactory.getLogger(StockSync.class);

    public StockSync(Stock stock, Shards shards,
                     @Value("${growth.stock.batch-size}") int batchSize,
                     @Value("${growth.stock.max-batches}") int maxBatches,
                     @Value("${growth.stock.max-run-ms}") long maxRunMs) {
        if (batchSize < 1 || batchSize > 10000 || maxBatches < 1 || maxRunMs < 1)
            throw new IllegalArgumentException(
                    "stock batch-size must be 1..10000, max-batches and max-run-ms must be positive");
        this.stock = stock;
        this.sql = shards.sql(0);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(sql.getDataSource()));
        this.batchSize = batchSize;
        this.maxBatches = maxBatches;
        this.budgetNanos = TimeUnit.MILLISECONDS.toNanos(maxRunMs);
    }

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void flush() {
        long start = System.nanoTime();
        for (int i = 0; i < maxBatches; i++) {
            List<String> batch = stock.due(batchSize);
            if (batch.isEmpty()) return;
            List<String> committed = syncBatch(batch);
            if (committed.isEmpty()) return;
            try {
                stock.acknowledge(committed);
            } catch (Exception ex) {
                log.error("stock acknowledgement pending for {} tasks", committed.size(), ex);
                return;
            }
            // Stop on partial failure so we never spin on the same unacknowledged tasks.
            if (committed.size() < batchSize || System.nanoTime() - start >= budgetNanos) return;
        }
    }

    private List<String> syncBatch(List<String> batch) {
        Map<Long, List<String>> groups = new LinkedHashMap<>();
        for (String item : batch) {
            try {
                int separator = item.indexOf(':');
                long prize = Long.parseLong(item.substring(0, separator));
                String order = item.substring(separator + 1);
                // INSERT IGNORE also tolerates truncation. Reject malformed IDs before SQL.
                if (!order.matches("[a-zA-Z0-9_-]{1,36}"))
                    throw new IllegalArgumentException("invalid order ID");
                groups.computeIfAbsent(prize, ignored -> new ArrayList<>()).add(item);
            } catch (IllegalArgumentException | IndexOutOfBoundsException ex) {
                log.error("invalid stock task {}", item, ex);
            }
        }

        List<String> committed = new ArrayList<>(batch.size());
        groups.forEach((prize, items) -> {
            try {
                tx.executeWithoutResult(status -> apply(prize, items));
                committed.addAll(items);
            } catch (Exception ex) {
                log.error("stock sync pending for prize {}", prize, ex);
            }
        });
        return committed;
    }

    private void apply(long prize, List<String> items) {
        String values = String.join(",", Collections.nCopies(items.size(), "(?,?,CURRENT_TIMESTAMP)"));
        List<Object> args = new ArrayList<>(items.size() * 2);
        for (String item : items) {
            args.add(item.substring(item.indexOf(':') + 1));
            args.add(prize);
        }
        // One multi-row statement returns the number of newly inserted receipts, excluding replays.
        int added = sql.update("insert ignore into stock_receipt (order_id,prize_id,synced_at) values "
                + values, args.toArray());
        if (added == 0) return;
        if (sql.update("update activity_award set remaining=remaining-? where id=? and remaining>=?",
                added, prize, added) != 1)
            throw new IllegalStateException("stock divergence " + prize);
    }
}
