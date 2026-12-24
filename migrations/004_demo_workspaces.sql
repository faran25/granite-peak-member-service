CREATE TABLE IF NOT EXISTS demo_workspaces(
 tenant text PRIMARY KEY REFERENCES tenants(id) ON DELETE CASCADE,
 expires_at timestamptz NOT NULL
);
INSERT INTO schema_migrations VALUES(4) ON CONFLICT DO NOTHING;
