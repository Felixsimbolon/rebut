-- Nullable because events made before the storefront showed details have none.
ALTER TABLE event ADD COLUMN venue text;
ALTER TABLE event ADD COLUMN city text;
ALTER TABLE event ADD COLUMN starts_at timestamptz;
ALTER TABLE event ADD COLUMN description text;
