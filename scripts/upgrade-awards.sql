-- MySQL 8, one-time upgrade from d51f8ba. Back up first, drain pending draws and pause writers.
-- Run in the catalog database only.
ALTER TABLE award ADD COLUMN award_type VARCHAR(16), ADD COLUMN award_config VARCHAR(512);
UPDATE award SET award_type='CREDIT',award_config=JSON_OBJECT('amount',credits);
ALTER TABLE award MODIFY award_type VARCHAR(16) NOT NULL,
 MODIFY award_config VARCHAR(512) NOT NULL, DROP COLUMN credits;
