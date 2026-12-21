package io.growth.infra;

import io.growth.domain.Campaign.Stock;

import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Component
public class StockSync {
    private final Stock stock;
    private final Shards shards;
    private static final Logger log = LoggerFactory.getLogger(StockSync.class);

    public StockSync(Stock stock, Shards shards) {
        this.stock = stock;
        this.shards = shards;
    }

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void flush() {
        var sql = shards.sql(0);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(sql.getDataSource()));
        Map<Long, List<String>> groups = new LinkedHashMap<>();
        for (String item : stock.due()) {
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

        groups.forEach((prize, items) -> {
            try {
                tx.executeWithoutResult(status -> apply(sql, prize, items));
            } catch (Exception ex) {
                log.error("stock sync pending for prize {}", prize, ex);
                return;
            }
            for (String item : items) {
                try {
                    stock.acknowledge(item);
                } catch (Exception ex) {
                    log.error("stock acknowledgement pending {}", item, ex);
                }
            }
        });
    }

    private void apply(JdbcTemplate sql, long prize, List<String> items) {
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
