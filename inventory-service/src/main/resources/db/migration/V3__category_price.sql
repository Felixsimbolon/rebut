-- Whole rupiah. The default only fills rows created before prices existed; new categories must state one.
ALTER TABLE ticket_category ADD COLUMN price bigint NOT NULL DEFAULT 0 CHECK (price >= 0);
ALTER TABLE ticket_category ALTER COLUMN price DROP DEFAULT;
