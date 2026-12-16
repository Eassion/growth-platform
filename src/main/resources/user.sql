CREATE TABLE IF NOT EXISTS wallet (
 user_id VARCHAR(64) PRIMARY KEY, points BIGINT NOT NULL, blocked BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS account (
 user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL, tickets INT NOT NULL,
 used_total INT NOT NULL, completed INT NOT NULL, day_key DATE NOT NULL, used_day INT NOT NULL,
 month_key VARCHAR(7) NOT NULL, used_month INT NOT NULL, PRIMARY KEY(user_id,activity_id)
);
CREATE TABLE IF NOT EXISTS outbox (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, amount INT NOT NULL, sent BOOLEAN NOT NULL,
 retry_at BIGINT NOT NULL, attempts INT NOT NULL, INDEX ix_retry(sent,retry_at)
);
CREATE TABLE IF NOT EXISTS ledger (
 event_id VARCHAR(100) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, points_delta INT NOT NULL, ticket_delta INT NOT NULL,
 created_at DATETIME NOT NULL, INDEX ix_user(user_id,created_at)
);
