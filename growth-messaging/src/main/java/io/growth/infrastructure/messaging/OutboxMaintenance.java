package io.growth.infrastructure.messaging;

import io.growth.infrastructure.datasource.Shards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Component
public class OutboxMaintenance {
    private static final Logger log = LoggerFactory.getLogger(OutboxMaintenance.class);
    private static final int BATCH = 500;
    private final Shards shards;
    private final int retentionDays;

    public OutboxMaintenance(Shards shards, @Value("${growth.outbox.retention-days:30}") int retentionDays) {
        if (retentionDays < 1) throw new IllegalArgumentException("retention-days must be positive");
        this.shards = shards;
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${growth.outbox.archive-ms:60000}")
    public void archive() {
        var cutoff = Timestamp.from(Instant.now().minus(retentionDays, ChronoUnit.DAYS));
        for (int db = 1; db <= 2; db++) {
            try {
                var sql = shards.sql(db);
                for (int i = 0; i < 10; i++) {
                    int moved = OutboxWorker.transaction(sql).execute(s -> moveBatch(sql, cutoff));
                    if (moved > 0) log.info("Outbox shard={} archived={}", db, moved);
                    if (moved < BATCH) break;
                }
            } catch (RuntimeException ex) {
                log.error("Outbox archive rolled back on shard {}", db, ex);
            }
        }
    }

    private int moveBatch(JdbcTemplate sql, Timestamp cutoff) {
        List<String> ids = sql.queryForList("""
                select event_id from outbox where status='CONSUMED' and consumed_at<?
                order by consumed_at,event_id limit ? for update skip locked
                """, String.class, cutoff, BATCH);
        if (ids.isEmpty()) return 0;
        var named = new NamedParameterJdbcTemplate(sql);
        var args = Map.of("ids", ids);
        int copied = named.update("""
                insert into outbox_archive(event_id,user_id,activity_id,kind,amount,attempts,created_at,consumed_at)
                select event_id,user_id,activity_id,kind,amount,attempts,created_at,consumed_at
                from outbox where event_id in (:ids)
                """, args);
        if (copied != ids.size() || named.update("delete from outbox where event_id in (:ids)", args) != copied)
            throw new IllegalStateException("Outbox archive count mismatch");
        return copied;
    }

    private record Summary(String status, long total, Instant oldest) {}

    @Scheduled(fixedDelayString = "${growth.outbox.monitor-ms:60000}")
    public void monitor() {
        for (int db = 1; db <= 2; db++) {
            try {
                var sql = shards.sql(db);
                var counts = sql.query("""
                        select status,count(*) as total,min(created_at) as oldest
                        from outbox where status in ('INIT','SENDING','SENT','FAILED') group by status
                        """, (r, i) -> new Summary(r.getString(1), r.getLong(2), r.getTimestamp(3).toInstant()));
                log.info("Outbox shard={} pendingAndFailed={}", db, counts);
                for (var row : counts) {
                    if ("FAILED".equals(row.status()))
                        log.error("Outbox manual recovery required shard={} count={}", db, row.total());
                    else if (row.oldest().isBefore(Instant.now().minusSeconds(300)))
                        log.warn("Outbox backlog over 5 minutes shard={} {}", db, row);
                }
            } catch (RuntimeException ex) {
                log.error("Outbox monitor failed on shard {}", db, ex);
            }
        }
    }
}
