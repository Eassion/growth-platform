-- MySQL 8, run once per user database after draining pending draws.
-- Zero denotes an unknown historical daily ordinal. Existing activities retain UNLOCK.
ALTER TABLE draw_order_000 ADD COLUMN day_draw_no INT NOT NULL DEFAULT 0 AFTER completed_before;
ALTER TABLE draw_order_001 ADD COLUMN day_draw_no INT NOT NULL DEFAULT 0 AFTER completed_before;
ALTER TABLE draw_order_002 ADD COLUMN day_draw_no INT NOT NULL DEFAULT 0 AFTER completed_before;
ALTER TABLE draw_order_003 ADD COLUMN day_draw_no INT NOT NULL DEFAULT 0 AFTER completed_before;
