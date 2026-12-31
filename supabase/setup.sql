-- Run once as postgres in the Supabase SQL Editor on a new project.
-- Set the login password separately. Never put a password in this script.
BEGIN;
CREATE ROLE nhipvi_api LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
CREATE SCHEMA nhipvi;
REVOKE ALL ON SCHEMA nhipvi FROM PUBLIC, anon, authenticated, service_role;
GRANT USAGE ON SCHEMA nhipvi TO nhipvi_api;

CREATE TABLE nhipvi.nv_account (
    id UUID PRIMARY KEY,
    google_subject VARCHAR(255) NOT NULL UNIQUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE nhipvi.nv_premium (
    account_id UUID PRIMARY KEY REFERENCES nhipvi.nv_account(id) ON DELETE CASCADE,
    valid_until TIMESTAMP WITH TIME ZONE NOT NULL
);

REVOKE ALL ON ALL TABLES IN SCHEMA nhipvi FROM PUBLIC, anon, authenticated, service_role;
ALTER TABLE nhipvi.nv_account ENABLE ROW LEVEL SECURITY;
ALTER TABLE nhipvi.nv_premium ENABLE ROW LEVEL SECURITY;

-- Spring validates Google tokens and scopes each query to the verified subject.
-- These policies restrict database roles, not individual Google users.
GRANT SELECT, INSERT (id, google_subject), DELETE ON nhipvi.nv_account TO nhipvi_api;
GRANT SELECT ON nhipvi.nv_premium TO nhipvi_api;
CREATE POLICY account_read ON nhipvi.nv_account FOR SELECT TO nhipvi_api USING (true);
CREATE POLICY account_register ON nhipvi.nv_account FOR INSERT TO nhipvi_api WITH CHECK (true);
CREATE POLICY account_remove ON nhipvi.nv_account FOR DELETE TO nhipvi_api USING (true);
CREATE POLICY premium_read ON nhipvi.nv_premium FOR SELECT TO nhipvi_api USING (true);
COMMIT;

SELECT relname AS table_name, relrowsecurity AS rls_enabled,
       has_table_privilege('nhipvi_api', oid, 'SELECT') AS api_can_read,
       has_table_privilege('nhipvi_api', oid, 'UPDATE') AS api_can_update
FROM pg_class
WHERE relnamespace = 'nhipvi'::regnamespace AND relkind = 'r'
ORDER BY relname;
