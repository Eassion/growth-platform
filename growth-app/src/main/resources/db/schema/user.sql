CREATE TABLE IF NOT EXISTS behavior_record (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, behavior_code VARCHAR(32) NOT NULL,
 earned_on DATE NOT NULL, INDEX ix_behavior(user_id,behavior_code,earned_on)
);
CREATE TABLE IF NOT EXISTS wallet (
 user_id VARCHAR(64) PRIMARY KEY, points BIGINT NOT NULL, blocked BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS account (
 user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL, tickets INT NOT NULL,
 used_total INT NOT NULL, completed INT NOT NULL, day_key DATE NOT NULL, used_day INT NOT NULL,
 month_key VARCHAR(7) NOT NULL, used_month INT NOT NULL, PRIMARY KEY(user_id,activity_id)
);
CREATE TABLE IF NOT EXISTS outbox (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NULL,
 kind VARCHAR(16) NOT NULL, amount INT NOT NULL,
 status VARCHAR(12) NOT NULL DEFAULT 'INIT', retry_at BIGINT NOT NULL DEFAULT 0,
 attempts INT NOT NULL DEFAULT 0, last_error VARCHAR(128),
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, consumed_at DATETIME,
 INDEX ix_retry(status,retry_at), INDEX ix_archive(status,consumed_at),
 INDEX ix_backlog(status,created_at)
);
CREATE TABLE IF NOT EXISTS outbox_archive (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NULL,
 kind VARCHAR(16) NOT NULL, amount INT NOT NULL, attempts INT NOT NULL,
 created_at DATETIME NOT NULL, consumed_at DATETIME NOT NULL,
 archived_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX ix_archived(archived_at)
);
CREATE TABLE IF NOT EXISTS ledger (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NULL,
 kind VARCHAR(16) NOT NULL, points_delta INT NOT NULL, ticket_delta INT NOT NULL,
 created_at DATETIME NOT NULL, INDEX ix_user(user_id,created_at)
);
CREATE TABLE IF NOT EXISTS award_record (
 event_id VARCHAR(100) PRIMARY KEY, order_id VARCHAR(36) NOT NULL UNIQUE,
 user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL, prize_id BIGINT NOT NULL,
 title VARCHAR(100) NOT NULL, award_type VARCHAR(16) NOT NULL, award_value BIGINT NOT NULL,
 status VARCHAR(24) NOT NULL, created_at DATETIME NOT NULL, processed_at DATETIME,
 INDEX ix_rewards(user_id,activity_id,created_at)
);
CREATE TABLE IF NOT EXISTS membership (
 user_id VARCHAR(64) PRIMARY KEY, expires_ms BIGINT NOT NULL
);
