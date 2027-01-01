-- Run as the project owner before enabling Play Billing. Keep this schema private.
BEGIN;
CREATE TABLE IF NOT EXISTS nhipvi.nv_play_purchase (
    token VARCHAR(2048) PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES nhipvi.nv_account(id) ON DELETE CASCADE,
    product VARCHAR(64) NOT NULL,
    valid_until TIMESTAMPTZ NOT NULL,
    checked_at TIMESTAMPTZ NOT NULL,
    acknowledged BOOLEAN NOT NULL
);
CREATE INDEX IF NOT EXISTS nv_play_owner ON nhipvi.nv_play_purchase(account_id);
ALTER TABLE nhipvi.nv_play_purchase ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON nhipvi.nv_play_purchase FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE(valid_until,checked_at,acknowledged) ON nhipvi.nv_play_purchase TO nhipvi_api;
DROP POLICY IF EXISTS play_api ON nhipvi.nv_play_purchase;
CREATE POLICY play_api ON nhipvi.nv_play_purchase TO nhipvi_api USING (true) WITH CHECK (true);
COMMIT;
