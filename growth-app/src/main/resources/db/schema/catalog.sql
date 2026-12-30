CREATE TABLE IF NOT EXISTS behavior_reward (
 behavior_code VARCHAR(32) PRIMARY KEY, reward_points INT NOT NULL CHECK (reward_points > 0),
 limit_type VARCHAR(8) NOT NULL CHECK (limit_type IN ('DAY','LIFETIME')),
 limit_count INT NOT NULL CHECK (limit_count > 0), enabled BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS activity (
 id BIGINT PRIMARY KEY, opens_at DATETIME NOT NULL, closes_at DATETIME NOT NULL,
 point_cost INT NOT NULL, ticket_pack INT NOT NULL, daily_limit INT NOT NULL,
 monthly_limit INT NOT NULL, total_limit INT NOT NULL
);
CREATE TABLE IF NOT EXISTS activity_pool (
 activity_id BIGINT NOT NULL, pool_id BIGINT NOT NULL, algorithm VARCHAR(12) NOT NULL,
 PRIMARY KEY(activity_id,pool_id)
);
CREATE TABLE IF NOT EXISTS pool_rule (
 activity_id BIGINT NOT NULL, priority_no INT NOT NULL, rule_code VARCHAR(32) NOT NULL,
 threshold_value INT NOT NULL, pool_id BIGINT, PRIMARY KEY(activity_id,priority_no),
 FOREIGN KEY(activity_id,pool_id) REFERENCES activity_pool(activity_id,pool_id)
);
CREATE TABLE IF NOT EXISTS award (
 id BIGINT PRIMARY KEY, title VARCHAR(100) NOT NULL,
 award_type VARCHAR(16) NOT NULL, award_config VARCHAR(512) NOT NULL
);
CREATE TABLE IF NOT EXISTS activity_award (
 id BIGINT PRIMARY KEY, activity_id BIGINT NOT NULL, award_id BIGINT NOT NULL,
 initial_stock INT NOT NULL, remaining INT NOT NULL, root_node BIGINT,
 UNIQUE(activity_id,id), FOREIGN KEY(award_id) REFERENCES award(id)
);
CREATE TABLE IF NOT EXISTS pool_award (
 activity_id BIGINT NOT NULL, pool_id BIGINT NOT NULL, prize_id BIGINT NOT NULL,
 weight INT NOT NULL, PRIMARY KEY(activity_id,pool_id,prize_id),
 FOREIGN KEY(activity_id,pool_id) REFERENCES activity_pool(activity_id,pool_id),
 FOREIGN KEY(activity_id,prize_id) REFERENCES activity_award(activity_id,id)
);
CREATE TABLE IF NOT EXISTS rule_node (
 activity_id BIGINT NOT NULL, node_id BIGINT NOT NULL, kind VARCHAR(24) NOT NULL,
 argument_value BIGINT NOT NULL, pass_id BIGINT, fail_id BIGINT,
 PRIMARY KEY(activity_id,node_id)
);
CREATE TABLE IF NOT EXISTS stock_receipt (
 order_id VARCHAR(36) PRIMARY KEY, prize_id BIGINT NOT NULL, synced_at DATETIME NOT NULL
);
