CREATE UNIQUE INDEX IF NOT EXISTS source_v2_event_identity ON source_events(tenant,feed,(payload->>'_event_id')) WHERE payload ? '_event_id';
INSERT INTO schema_migrations VALUES(5) ON CONFLICT DO NOTHING;
