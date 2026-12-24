# Architecture and scaling

I used Java 21 and Spring Boot for the backend, hosted on Render, with Vercel serving the landing page and forwarding API requests. Neon PostgreSQL holds source records, golden members, aliases, sessions and contact outcomes. Tenant identity comes from server-issued sessions, and queries and database keys are tenant scoped. Transactions and canonical record fingerprints make imports replay-safe. I kept contact outcomes separate from vendor data so imports cannot erase them.

I chose PostgreSQL for its transactions, constraints and indexed lookups. The trade-off is that horizontal write scaling needs more coordination, while indexes and retained source history add storage and maintenance costs. Object storage would be cheaper for raw exports, but would not replace relational integrity or interactive member lookups.

For 5M members per tenant across roughly 120 feeds, I would move ingestion behind a durable queue. Nightly exports would go into encrypted object storage, then be validated and split into bounded chunks. Workers would update affected member groups incrementally. Per-tenant concurrency limits, bounded connection pools and queue-depth thresholds would provide backpressure. Producers would pause when the database is saturated and respect vendor rate limits and Retry-After responses.

Workers would acknowledge chunks only after commit. Idempotency constraints would make at-least-once delivery safe. I would retry transient failures with exponential backoff and jitter, and send permanent failures or exhausted retries to an encrypted dead-letter store with sanitized errors and restricted evidence references. Chunk-level progress would expose partial failures and support targeted replay. An export would be marked complete only when all required chunks succeed.

The deployed service uses bounded transactional imports and manual ingestion. The queue, workers and large-scale incremental processing are proposed extensions, not implemented features.
