-- Apply once after version 3. Gives more records a small icon of their own. Existing records are untouched.
--
-- icon is the name of one of the apps' icons (shared/icons.json) or an emoji. icon_attachment_id is the user's own picture
-- and comes before it. Merchants keep their picture in logo_attachment_id, and items use their first photo.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;

ALTER TABLE payment_source ADD COLUMN icon TEXT;
ALTER TABLE payment_source ADD COLUMN icon_attachment_id TEXT REFERENCES attachment(id);
ALTER TABLE payment_method ADD COLUMN icon TEXT;
ALTER TABLE payment_method ADD COLUMN icon_attachment_id TEXT REFERENCES attachment(id);
ALTER TABLE category ADD COLUMN icon_attachment_id TEXT REFERENCES attachment(id);
ALTER TABLE platform ADD COLUMN icon TEXT;
ALTER TABLE item ADD COLUMN icon TEXT;

PRAGMA user_version = 4;
COMMIT;
