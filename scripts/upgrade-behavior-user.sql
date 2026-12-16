-- Run once on each user shard. Preserve historical activity IDs.
ALTER TABLE outbox MODIFY activity_id BIGINT NULL;
ALTER TABLE ledger MODIFY activity_id BIGINT NULL;
