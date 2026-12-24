CREATE TABLE IF NOT EXISTS login_limits(key text PRIMARY KEY, attempts integer NOT NULL, reset_at timestamptz NOT NULL);
CREATE TABLE IF NOT EXISTS golden_redirects(tenant text NOT NULL REFERENCES tenants(id), old_id text NOT NULL, source_anchor text NOT NULL, PRIMARY KEY(tenant,old_id));
INSERT INTO schema_migrations VALUES(2) ON CONFLICT DO NOTHING;
