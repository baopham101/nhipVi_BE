-- Apply after billing-history.sql, before setting PLAY_TOKEN_KEY on Render.
-- This script never receives the encryption key or returns purchase tokens.
BEGIN;
-- Require billing-history.sql before any change.
SELECT purchase_id,play_state FROM nhipvi.nv_play_purchase WHERE false;
ALTER TABLE nhipvi.nv_play_purchase ADD COLUMN IF NOT EXISTS token_cipher TEXT;
GRANT UPDATE(token,token_cipher) ON nhipvi.nv_play_purchase TO nhipvi_api;

CREATE TABLE IF NOT EXISTS nhipvi.nv_play_vault (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    key_check TEXT
);
INSERT INTO nhipvi.nv_play_vault (id) VALUES (1) ON CONFLICT DO NOTHING;
ALTER TABLE nhipvi.nv_play_vault ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON nhipvi.nv_play_vault FROM PUBLIC, anon, authenticated, service_role, nhipvi_api;
GRANT SELECT, UPDATE(key_check) ON nhipvi.nv_play_vault TO nhipvi_api;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policies WHERE schemaname='nhipvi'
        AND tablename='nv_play_vault' AND policyname='vault_api') THEN
        CREATE POLICY vault_api ON nhipvi.nv_play_vault TO nhipvi_api USING (id=1) WITH CHECK (id=1);
    END IF;
END;
$$;

CREATE OR REPLACE FUNCTION nhipvi.guard_play_vault() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog AS $$
BEGIN
    IF OLD.key_check IS NOT NULL OR NEW.key_check IS NULL OR NEW.key_check NOT LIKE 'v1.%' THEN
        RAISE EXCEPTION 'Play vault is already initialized or invalid';
    END IF;
    RETURN NEW;
END;
$$;
CREATE OR REPLACE TRIGGER protect_play_vault BEFORE UPDATE ON nhipvi.nv_play_vault
FOR EACH ROW EXECUTE FUNCTION nhipvi.guard_play_vault();

CREATE OR REPLACE FUNCTION nhipvi.guard_play_token() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog AS $$
DECLARE sealed boolean;
BEGIN
    SELECT key_check IS NOT NULL INTO STRICT sealed FROM nhipvi.nv_play_vault WHERE id=1 FOR SHARE;
    IF sealed THEN
        IF NEW.token !~ '^sha256:[0-9a-f]{64}$' OR NEW.token_cipher IS NULL OR NEW.token_cipher NOT LIKE 'v1.%' THEN
            RAISE EXCEPTION 'Protected Play token required';
        END IF;
    ELSIF NEW.token_cipher IS NOT NULL OR NEW.token LIKE 'sha256:%' THEN
        RAISE EXCEPTION 'Initialize the Play vault first';
    END IF;
    RETURN NEW;
END;
$$;
CREATE OR REPLACE TRIGGER protect_play_token BEFORE INSERT OR UPDATE OF token,token_cipher
ON nhipvi.nv_play_purchase FOR EACH ROW EXECUTE FUNCTION nhipvi.guard_play_token();
COMMIT;
