package io.growth.activity.infrastructure.stock;

import io.growth.activity.domain.Campaign.Stock;
import io.growth.infrastructure.datasource.Shards;

import org.slf4j.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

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
        for (String item : stock.due()) {
            try {
                String[] parts = item.split(":");
                long prize = Long.parseLong(parts[0]);
                try {
                    tx.executeWithoutResult(
                            s -> {
                                sql.update(
                                        "insert into stock_receipt values(?,?,CURRENT_TIMESTAMP)",
                                        parts[1],
                                        prize);
                                if (sql.update(
                                                "update activity_award set remaining=remaining-1"
                                                    + " where id=? and remaining>0",
                                                prize)
                                        != 1)
                                    throw new IllegalStateException("stock divergence " + prize);
                            });
                } catch (DuplicateKeyException alreadyApplied) {
                    // A prior worker committed before acknowledging.
                }
                stock.acknowledge(item);
            } catch (Exception ex) {
                log.error("stock sync pending {}", item, ex);
            }
        }
    }
}
