-- MySQL 8. Stop ALL old writers/listeners first. Back up and run once per user shard.
-- Old rows have no timestamps. Use migration time as the earliest archive baseline.
ALTER TABLE outbox
 ADD COLUMN status VARCHAR(12) NOT NULL DEFAULT 'INIT',
 ADD COLUMN last_error VARCHAR(128),
 ADD COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 ADD COLUMN consumed_at DATETIME;
UPDATE outbox o
 LEFT JOIN ledger l ON l.event_id=o.event_id
 LEFT JOIN award_record a ON a.event_id=o.event_id AND a.status<>'PENDING'
 SET o.status=IF(l.event_id IS NOT NULL OR a.event_id IS NOT NULL,'CONSUMED','INIT'),
     o.consumed_at=IF(l.event_id IS NOT NULL OR a.event_id IS NOT NULL,CURRENT_TIMESTAMP,NULL),
     o.retry_at=0,
     o.attempts=IF(l.event_id IS NOT NULL OR a.event_id IS NOT NULL,o.attempts,0);
ALTER TABLE outbox DROP INDEX ix_retry, DROP COLUMN sent,
 MODIFY COLUMN attempts INT NOT NULL DEFAULT 0, MODIFY COLUMN retry_at BIGINT NOT NULL DEFAULT 0,
 ADD INDEX ix_retry(status,retry_at), ADD INDEX ix_archive(status,consumed_at),
 ADD INDEX ix_backlog(status,created_at);
-- outbox_archive is provisioned by db/schema/user.sql on startup.
