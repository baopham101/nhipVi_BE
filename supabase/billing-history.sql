-- Run as the schema owner AFTER deploying the history-aware API.
BEGIN;
ALTER TABLE nhipvi.nv_play_purchase
    ADD COLUMN IF NOT EXISTS purchase_id UUID NOT NULL DEFAULT gen_random_uuid(),
    ADD COLUMN IF NOT EXISTS play_state VARCHAR(32) NOT NULL DEFAULT 'legacy',
    ADD COLUMN IF NOT EXISTS play_expires_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS base_plan VARCHAR(16),
    ADD COLUMN IF NOT EXISTS renewal VARCHAR(16),
    ALTER COLUMN valid_until DROP NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS nv_play_purchase_id ON nhipvi.nv_play_purchase(purchase_id);
GRANT UPDATE(play_state,play_expires_at,base_plan,renewal) ON nhipvi.nv_play_purchase TO nhipvi_api;

-- Never infer a missing date from the last sync. Preserve existing paid access.
UPDATE nhipvi.nv_play_purchase
SET play_expires_at = CASE WHEN product='nhipvi_premium' AND valid_until > TIMESTAMPTZ 'epoch'
                           THEN valid_until END,
    valid_until = NULLIF(valid_until,TIMESTAMPTZ 'epoch')
WHERE play_state='legacy' AND play_expires_at IS NULL AND valid_until IS NOT NULL;

CREATE TABLE IF NOT EXISTS nhipvi.nv_play_history (
    event_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    purchase_id UUID NOT NULL REFERENCES nhipvi.nv_play_purchase(purchase_id) ON DELETE CASCADE,
    observed_at TIMESTAMPTZ NOT NULL,
    play_state VARCHAR(32) NOT NULL,
    base_plan VARCHAR(16),
    renewal VARCHAR(16),
    play_expires_at TIMESTAMPTZ,
    access_until TIMESTAMPTZ,
    acknowledged BOOLEAN NOT NULL
);
CREATE INDEX IF NOT EXISTS nv_play_history_purchase ON nhipvi.nv_play_history(purchase_id,observed_at);
ALTER TABLE nhipvi.nv_play_history ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON nhipvi.nv_play_history FROM PUBLIC, anon, authenticated, service_role, nhipvi_api;

INSERT INTO nhipvi.nv_play_history(purchase_id,observed_at,play_state,base_plan,renewal,play_expires_at,access_until,acknowledged)
SELECT purchase_id,checked_at,play_state,base_plan,renewal,play_expires_at,valid_until,acknowledged
FROM nhipvi.nv_play_purchase p
WHERE NOT EXISTS (SELECT 1 FROM nhipvi.nv_play_history h WHERE h.purchase_id=p.purchase_id);

-- Only this trigger writes history. Never copy purchase tokens or identity data.
CREATE OR REPLACE FUNCTION nhipvi.record_play_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP='UPDATE' AND
        (OLD.play_state,OLD.base_plan,OLD.renewal,OLD.play_expires_at,OLD.valid_until,OLD.acknowledged)
        IS NOT DISTINCT FROM
        (NEW.play_state,NEW.base_plan,NEW.renewal,NEW.play_expires_at,NEW.valid_until,NEW.acknowledged)
    THEN RETURN NEW;
    END IF;
    INSERT INTO nhipvi.nv_play_history(purchase_id,observed_at,play_state,base_plan,renewal,play_expires_at,access_until,acknowledged)
    VALUES (NEW.purchase_id,clock_timestamp(),NEW.play_state,NEW.base_plan,NEW.renewal,
            NEW.play_expires_at,NEW.valid_until,NEW.acknowledged);
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION nhipvi.record_play_change() FROM PUBLIC, anon, authenticated, service_role, nhipvi_api;
CREATE OR REPLACE TRIGGER nv_play_changed
AFTER INSERT OR UPDATE ON nhipvi.nv_play_purchase
FOR EACH ROW EXECUTE FUNCTION nhipvi.record_play_change();
COMMIT;
