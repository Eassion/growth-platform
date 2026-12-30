CREATE TABLE IF NOT EXISTS draw_order_SUFFIX (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(64) NOT NULL, activity_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL, pool_id BIGINT NOT NULL, candidate BIGINT NOT NULL,
 completed_before INT NOT NULL, day_draw_no INT NOT NULL, result_id BIGINT, created_at BIGINT NOT NULL,
 UNIQUE(user_id,activity_id,request_id), INDEX ix_pending_SUFFIX(result_id,created_at)
);

