-- Run once on the configuration database after backing up activity.
ALTER TABLE activity DROP COLUMN checkin_points;
