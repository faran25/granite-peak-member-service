# Granite Peak member service

Java 21 / Spring Boot 3.5.16 API with persistent PostgreSQL golden records, source provenance, tenant-scoped sessions, and durable contact outcomes. The minimal admin view shows ingestion freshness and failures; there is no worklist UI.

Public entry point: **https://granite-peak-member-service.vercel.app**. The deployed Java service uses Vercel as the public status site and API reverse proxy, Render Free for the JVM, and the existing Neon Free PostgreSQL database in US East. Java origin: https://granite-peak-member-api.onrender.com. Verified December 25, 2026 (IST). Java does not execute inside Vercel Functions.

## Source schema v2 cutover

Both vendor envelopes are accepted directly by the existing `POST /v1/ingest` endpoint (admin session required). V2 accepts `schema_version:"2.0"`, `delivered_at`, and `events`; v1 overlap accepts `schema_version:"1.0"`, `delivered_at`, and `data` (optional `snapshot_date`). The original `kind/feed/snapshot_date/data` contract still works. See [the vendor mapping](docs/schema_v2_mapping.md) and [the change note](CHANGE_NOTE.md).

Sofia confirmed that v1 file `delivered_at` and v2 `updatedAt` determine source ordering, with v2 winning equal-time field conflicts. Missing fields/blocks preserve prior values. **Explicit null also preserves values**, an implementation assumption; clearing contact details needs a future explicit-clear contract. Risk tiers 1–4 map to Low/Moderate/High/Very High; known language codes en/es/ar map to existing display labels, while unknown codes remain strings. V2 without a last-contact block does not require or fabricate outreach timestamps. The supplied v1 overlap uses semicolon-delimited gap strings; the v1 adapter normalizes these to validated measure arrays. Original array inputs remain accepted.

Consent is special: an opt-out/revocation from either version blocks outreach until a strictly newer v2 `granted`. My conservative merged-alias rule compares that grant against **every** revocation in the merged component; a grant/revocation tie stays blocked. Later v1 false does not restore consent. Enrollment restrictions remain conservative as previously documented.

I chose reprocessing from retained immutable evidence rather than changing golden-table schemas. The adapter stores canonical partial fields and provenance; existing alias groups are explicitly preserved during transactional rebuilds, even when identity fields change. Outcomes remain separate and reattach transactionally. Event IDs are unique per tenant/feed at the PostgreSQL boundary; identical delivery is a no-op and reuse with changed content returns 409. Fields within an equal-version/equal-time conflict use a canonical content-hash tie-break.

`POST /v1/reprocess` with `{}` rebuilds the authenticated administrator's tenant, preserving aliases and outcomes. Imports also rebuild affected tenant projections. Vendor file arrival time is not used for v2. Old exports without delivered_at retain the documented legacy timestamp fallback; overlap files must carry delivered_at. A gap list is dated by its source event (or legacy snapshot), so earlier claims do not erase a later reopened gap.

V1 remains enabled for overlap and rollback; automatic rejection at the deprecation deadline is deferred. Set `VERIDIAN_V2_ENABLED=false` on the Java service to reject new v2 intake with 503 while retaining accepted evidence, consent and outcomes. This is an intake rollback, not a return to an older merge engine. Do not deploy historical merge code against the new ledger: a full code/data rollback requires controlled projection recovery, retaining newer revocations and outcomes. A private pre-cutover backup is kept locally, outside Git and deployment assets.

Cutover verification: 24 tests passed with zero failures, errors or skips. The supplied v2 file contains six deliveries for five unique events; five unique v2 events and two v1 overlap records were accepted. The protected tenant now has 117 golden members. Live replay, repeated reprocessing, field precedence, consent and affected worklist exclusions passed; pre-existing alias groups and outcome counts were preserved.

A follow-up live worklist check covered four old/new manager worklists, 28 returned entries and five affected golden members (three currently contactable). Returned member fields exactly matched current canonical records; source-clock precedence, consent exclusions, assignment moves, membership and priority ordering all passed. `scripts/verify-worklists.js` performs this read-only check using the ignored owner inputs and pre-cutover backup, printing aggregate results only.

Owner verification: `scripts/v2-check.js` reads ignored cutover files, checks event replay and reprocessing stability, preserves pre-existing alias groups and outcome counts, and prints aggregates only. Synthetic regression fixtures in `V2Test` and `PostgresTest` cover field precedence, omission/null handling, consent across aliases, conflicting event IDs and tenant isolation. No raw cutover records are committed.

## Reviewer access — no private credentials needed

Open **https://granite-peak-member-service.vercel.app/admin** and use:

| Field | Public demo value |
| --- | --- |
| Actor | `reviewer-demo` |
| Password | `GranitePeak-Demo-2026` |

These are intentionally public **demo-launch details**, not credentials for the assessment tenant. Every successful demo sign-in creates a new isolated workspace, preloaded only with the invented fixtures committed in [demo/members.json](src/main/resources/demo/members.json) and [demo/claims.json](src/main/resources/demo/claims.json). A public sign-in never resumes another reviewer's workspace or exposes the supplied exports. Your returned session token is private to your workspace; keep it in your local API client.

Each workspace starts with **seven source members, one claim and six golden members**. Robert/Bob merge, their GSD gap closes through the alias claim, two ambiguous records stay separate, and the worklist excludes opted-out, pending and review records. All implemented read, ingest and outcome APIs are available within your own demo workspace.

Demo sessions expire after 15 idle minutes or one hour absolute. Each subsequent sign-in starts fresh, so reuse the same token for the entire API walkthrough. A separate browser sign-in creates a different workspace from an API sign-in. Public demo limits: 20 sign-in attempts per 15 minutes globally, 20 retained workspaces, 200 source events and 100 contact outcomes per workspace. A 429 means the shared demo is at capacity; retry later. Expired workspace data is cleaned on the next demo sign-in. There is no background cleanup scheduler.

### One-command deployed check

With Node 22 or later, run `node scripts/demo-check.js` from the repository. It needs no private environment file or account setup. It creates two demo workspaces, checks matching, claims, exact replay, priority exclusions, outcome retry and isolation, then signs out. Only aggregate results print. Run it once rather than repeatedly creating workspaces against the shared free-tier limits.

### API walkthrough

Use a REST client such as Postman. Set `Content-Type: application/json` for each POST. The first request needs no bearer token:

```http
POST https://granite-peak-member-service.vercel.app/v1/session
```

```json
{"actor":"reviewer-demo","password":"GranitePeak-Demo-2026"}
```

Expect 200 and a `token`. For all remaining requests, set `Authorization: Bearer YOUR_RETURNED_TOKEN`. Never put tokens or member values into URLs. Use the following POST routes and JSON bodies:

| Test | Route and JSON body | Expected |
| --- | --- | --- |
| Alias merge | `/v1/members/lookup` with `{"id":"REV-001"}`, then `{"id":"REV-002"}` | Same golden ID; both aliases; remaining gap `EED` |
| Priority and exclusions | `/v1/worklist` with `{"care_manager":"Review Manager"}` | Two entries: Robert/Bob before Avery; excludes opted-out, pending and ambiguous fixtures |
| Search | `/v1/members/search` with `{"care_manager":"Review Manager","measure":"EED"}` | Five golden records; search retains restricted records, while outreach excludes them |
| Replay members | `/v1/ingest` with the complete committed `demo/members.json` body | `inserted_events:0`, `members:6` |
| Replay claim | `/v1/ingest` with the complete committed `demo/claims.json` body | `inserted_events:0`, `members:6`; GSD remains closed |
| Log outcome | `/v1/outcomes` with `{"member_id":"REV-003","outcome":"no_answer","request_id":"f30c929e-3598-49f2-9ad0-257b760734c1"}` | 201; repeating the same request does not duplicate it |
| Outcome history | `/v1/outcomes/history` with `{"member_id":"REV-003"}` | Exactly one outcome after the preceding repeated request; remains after imports |
| Consent exclusion | `/v1/outcomes` with `{"member_id":"REV-004","outcome":"no_answer","request_id":"b1c98053-d8a5-4a67-a2c9-00ef1c4cccd4"}` | 409 `not_contactable` |
| Failure reporting | `/v1/ingest` with `{}`, then `/v1/status` with `{}` | 400 sanitized error, then status `failed:true`; replay a valid fixture to clear it |
| Authentication | Repeat a lookup without Authorization | 401 |
| Logout | `/v1/logout` with `{}`, then reuse the token | 204, then protected requests return 401 |

For a manual cross-tenant test, sign in twice and retain both returned tokens. With the first token import a new invented member using the documented envelope and a unique source ID. Lookup of that ID with the second token returns 404. Both sessions have their own preloaded fixtures; identical fixture IDs do not share records or outcomes across workspaces.

The original supplied exports produced 114 protected golden records; the v2 cutover adds three, bringing the protected tenant to 117. Public fixtures support reproducible deployed testing without publishing those records or live infrastructure credentials. PostgreSQL integration tests additionally verify the real import baseline, concurrency and isolation. The demo launch details cannot recover an expired workspace or its private token.

## Run locally

Requires JDK 21 and a PostgreSQL database. Maven is supplied through `mvnw`.

```sh
./mvnw test
./mvnw package
export DATABASE_URL='postgresql://user:password@localhost:5432/granite?sslmode=disable'
java -jar target/member-service-1.0.0.jar
```

Local port defaults to 8080 (`PORT` overrides it). For Neon, use its pooled `DATABASE_URL`, with TLS; Java uses the system CA trust store and verifies the hostname. Pool maximum: four connections, prepared statement threshold zero for PgBouncer. The application applies only unapplied numbered SQL migrations transactionally under an advisory lock. It does not drop or recreate application tables on startup.

To use Vercel's ignored `.env.local` without shell interpolation, optional Node 22 tooling is included:

```sh
npm ci
node scripts/run-java.mjs java -jar target/member-service-1.0.0.jar
```

To create an initial account, set `BOOTSTRAP_TENANT`, `BOOTSTRAP_ACTOR`, `BOOTSTRAP_PASSWORD` (at least 16 characters), and `BOOTSTRAP_ROLE` (`admin` or `manager`) for one startup. An existing actor is preserved. Remove bootstrap configuration afterwards. Alternatively, run `node --env-file=.env.local --env-file=YOUR_PRIVATE_BOOTSTRAP_FILE scripts/create-user.js`. Do not commit that file. Credentials belong in server-side secret configuration only.

Docker: `docker build -t granite-members .`, then `docker run --rm -p 8080:8080 --env-file YOUR_PRIVATE_ENV_FILE granite-members`. The multi-stage image builds with Java 21 and runs as a non-root user. Docker is separate packaging; Vercel does not run this image.

## Private assessment-tenant access

The repository owner has a locally generated admin account in **`.local/reviewer.env`**, excluded from Git, Docker, and Vercel uploads. Reviewers can use the public demo above without contacting the owner. The private account is for owner access to the supplied assessment exports; its live credentials are not published. Visit `/admin` to sign in and inspect freshness. API clients first exchange actor/password for a session token. Tokens are random, stored only as SHA-256 hashes, and expire after **15 minutes idle** or eight hours absolute for private accounts (one hour for demo workspaces). Browser admin tokens stay in memory. Explicit refresh is user activity; there is no background keepalive. Logout revokes the token. Passwords use salted scrypt; the Java implementation accepts the hashes created before the Java migration.

Actor identity is globally unique and is provisioned by the server administrator. Its tenant and role come from PostgreSQL, never from a request's tenant parameter. Administrators import and inspect ingestion status. Both roles can read records and log outcomes within their tenant. Per-care-manager authorization within a tenant is outside this assessment implementation.

## API contract

All `/v1` endpoints except login require `Authorization: Bearer SESSION_TOKEN`. All POST bodies use `Content-Type: application/json`. Reads use POST deliberately: member IDs and care-manager names must stay out of URL/access logs. Never put member data into query strings or paths.

| Method and route | Body | Response |
| --- | --- | --- |
| `GET /` | — | Public status landing page |
| `GET /admin` | — | Administrator login and freshness view |
| `GET /health` | — | `200 {"status":"ok"}` for process liveness |
| `GET /ready` | — | `200 {"status":"ready"}` when current schema is accessible; otherwise sanitized 503 |
| `POST /v1/session` | `actor`, `password` | `token`, `expires_in:28800` (demo: 3600), `idle_timeout:900` |
| `POST /v1/logout` | `{}` | 204 |
| `POST /v1/ingest` | See import format below | `inserted_events`, golden `members` count |
| `POST /v1/members/lookup` | `id` (source alias, current or historical golden ID) | Golden member, source aliases and review flag; otherwise 404 |
| `POST /v1/members/search` | `care_manager`, `measure`; optional `limit` 1–100 (default 50), `offset` 0–2000 | `data`, `limit`, `offset`; ID ordering |
| `POST /v1/worklist` | `care_manager` | `as_of`, ordered `data` with `priority_score` |
| `POST /v1/outcomes` | `member_id`, `outcome`, UUID `request_id` | 201 with outcome `id`; safe to retry same request |
| `POST /v1/outcomes/history` | `member_id` | `data` containing outcome ID, actor, outcome and server timestamp |
| `POST /v1/status` | `{}` | Last success/failure, snapshot date, sanitized failure code, `stale`, `failed` |

Outcome enum: `reached`, `no_answer`, `voicemail`, `declined`, `wrong_number`. Reusing an outcome request ID with different content/actor/member yields 409. Outcomes require an active, consenting, non-review member. Outcomes do not themselves close clinical gaps or update consent.

Errors contain only `error` and server-generated `request_id`: 400 invalid request, 401 absent/expired session, 403 role restriction, 404 unknown or cross-tenant member, 409 capacity/contactability/idempotency conflict, 413 oversized body, 429 sign-in limit, 500 sanitized internal failure, 503 readiness failure. Unknown JSON fields are rejected. Private-account login allows ten attempts per actor per 15-minute window, including successful attempts; public demo launch allows twenty shared attempts. This protects the assessment service but permits actor-specific denial of service; distributed/IP-aware abuse protection is a production cut.

## Importing exports

Member import envelope: `{"kind":"members","feed":"veridian","snapshot_date":"YYYY-MM-DD","data":[...]}`. Claim envelope: `{"kind":"claims","feed":"veridian","data":[...]}`. Source pagination envelope fields are deliberately removed by the client. Do not send metadata as a data import. Request limit: 200 records / 512 KiB. Assessment tenant cap: 2,000 distinct source events; demo workspace cap: 200. Requests are atomic; invalid batches are rejected and recorded as failed, without partial member changes. Retrying exact valid records does not change member counts or values. Ingestion status timestamps may change.

Keep the five original files only in ignored `.local/input/`. The optional client reads files locally, sends bodies over HTTPS and prints aggregate results only:

```sh
# Put SERVICE_URL, INGEST_ACTOR and INGEST_PASSWORD in an ignored env file.
node --env-file=YOUR_PRIVATE_CLIENT_ENV scripts/ingest.js \
  .local/input/members_page_1.json .local/input/members_page_2.json \
  .local/input/members_page_3.json .local/input/recent_claims.json
```

Freshness describes successful request batches, not completion of all vendor pages. Replay refreshes the import timestamp; the source snapshot date is displayed separately. There is no manifest completeness tracker, so a failed page must be retried before declaring a nightly export complete.

Nightly ingestion is **manual**, not scheduled. The illustrative vendor `.example` API is not contacted. The endpoint reports ingest failures and `/admin` shows failures and freshness older than 24 hours; no external alert delivery is configured. For a future vendor adapter, honor its five-requests/second limit and `Retry-After`; do not run an infinite scheduler in an HTTP function.

## Deploy and operate

The existing Render service is `srv-dcmnme2vcj2c73b33750`, on **Free**, Docker, **Virginia**, with `PORT=8080`, `/ready` as health check, and the same pooled Neon database provisioned in `iad1`. No database was replaced or reset during the Java migration. `render.yaml` records the configuration, with the database secret intentionally absent. Set that value privately in Render if recreating the service. The direct Render origin enforces the same application authentication as the Vercel route.

Deployments are manual. GitHub pushes preserve implementation history; Render auto-deploy is off, and no Vercel GitHub auto-deploy integration was configured. After tests pass:

```sh
render deploys create srv-dcmnme2vcj2c73b33750 --commit FULL_GIT_SHA --confirm --wait
# Verify the Java origin before switching/redeploying Vercel.
npx --yes vercel@69.10.0 link --project granite-peak-member-service
npx --yes vercel@69.10.0 deploy --prod --yes
```

Use the existing accounts/projects and stay on Free; do not provision paid resources. Vercel builds only `public/` and proxies `/v1/*`, `/health`, `/ready`, and `/admin` to Render. Database and auth connections remain in the Java server. Vercel's existing server-side environment configuration is not embedded in static assets. Render Free sleeps after 15 idle minutes and can take about a minute to wake; first requests can be slow or require retry. This free deployment cannot promise an always-warm latency SLO.

The initial Render startup hit a six-second PostgreSQL connection timeout; the underlying cold-start delay was not independently isolated. The JVM now allows a 30-second pool connection wait; subsequent health, readiness, replay and persistence checks succeeded. Startup failure logs contain only allowlisted exception class names, with no stack traces or raw configuration.

## Assumptions and discovered defects

These choices are implementation assumptions, **not stakeholder-confirmed rules**. Sofia's proposed follow-up confirmation never occurred.

- The actual schema has neither full date of birth nor address. The Stage 1 matching rule cannot be implemented. Automatic identity requires exact normalized nickname/name, birth year and valid ten-digit phone (optional US country code removed). The explicit nickname dictionary lives in `Merge.java`; it is intentionally finite. No fuzzy name-only match occurs. A shared phone or normalized name/year without full agreement flags separate records for review. A source ID with conflicting historical strong identities cannot bridge other people. Review records are excluded from outreach. This favors false negatives over false merges; shared household phones produce many review flags. No manual review-resolution endpoint is implemented.
- All 115 source IDs are distinct. The original pre-cutover rules yielded **114 golden records and 76 review flags**, not an assumed 115 unique people. Phones include incomplete/non-digit values; these remain stored but cannot form a strong identity. Actual exports contain 17 null contact timestamps. Mixed consent encodings are normalized: `Y/yes/TRUE/1` true, `N/no/FALSE/0/empty` false (case-insensitive). Unknown encodings reject the batch. Null/absent consent preserves evidence; if no explicit consent value exists, outreach is blocked.
- All source versions are retained. Legacy demographic evidence without source timestamps uses ascending `last_contact_at`, with canonical SHA-256 content hash breaking equal-time ties. Timestamped overlap/v2 events follow the confirmed source-clock rule above. Absent/null values preserve earlier non-null fields. Required `last_contact_at` must be present; explicit null means never contacted and uses `snapshot_date` at UTC midnight for ordering. An absent snapshot or absent timestamp field rejects the batch. This deliberately adapts the Stage 1 timestamp rule to actual nulls. **Outreach time is not a true demographic-update time**; stale demographics can win. A general vendor update timestamp is needed for production correctness.
- Gap lists use newest snapshot date first, then contact time and content hash. A newer snapshot can reopen a gap. Local outcomes affect contact history only, not demographics or gaps. Event instants, including timezone offsets, determine ordering. Claim arrival time is not used to decide service chronology.
- Claim mapping is explicit: `EED → EED`, `GSD → GSD`, `BCS-E → BCS-E`, `A1C-LAB → GSD`; `AWV` and all unknown codes do not close these measures. This is an assessment assumption, **not validated clinical qualification**. Notes are never used for clinical inference. Accepted/reversed status is absent and cannot be validated. A mapped service on/after the relevant gap snapshot closes that measure, including claims after December 16, 2026. Older services do not close newer gaps. Claims with service dates after received dates are rejected. No reversal or future-service policy is inferred.
- Claims without an explicit ID are deduplicated by canonical content, including received date and note. Changed metadata creates a separate evidence event, but gap closure remains set-based. Unknown source aliases remain pending evidence and reconcile when a member arrives. The provided eight claims all resolve to known aliases.
- Consent follows the v2 cutover rule above: any opt-out evidence blocks outreach until a strictly newer v2 grant. Enrollment is conservative: deceased wins over pending, pending over active, across all versions and duplicates. Only active members are contactable. Enrollment restrictions cannot be automatically cleared by a newer permissive record; a governed enrollment correction workflow is a cut.
- Priority is assumed, deterministic and risk-dominant: `riskRank*10000 + remainingGapCount*1000 + daysSinceContact`. Very High/High/Moderate/Low ranks are 4/3/2/1; unknown risk is 0. Days are floored in UTC, clamped to 0–365; never contacted is 366. Ties use golden ID ascending. Zero-gap, opted-out, pending, deceased and review records are excluded.
- Golden IDs derive from the lexicographically smallest source alias. When merges change a golden ID, historical golden redirects and source aliases preserve lookup. Outcome histories are anchored to a source alias and reconnected transactionally during rebuilds. Local server-timestamped outcomes survive imports, restarts and merges; older vendor contact history cannot overwrite newer local contact history.

## Deployment verification results

- Public demo launch details were verified through the final Vercel URL using `node scripts/demo-check.js`: matching, claims, exact replay, priority exclusions, outcome retry and isolation between independent sign-ins all passed. The homepage contains a sign-in link without health or API-documentation links.
- Final public Vercel landing, Java health, database readiness and admin sign-in page: 200. Status data requires an administrator session. Member lookup without authentication: 401. Cross-tenant lookup and outcome writes through Vercel: 404.
- All four supplied exports were ingested: 115 source members and eight claims; 123 immutable source events yield 114 golden members. Repeated and four concurrent file replays left member counts and canonical values unchanged. The pre-Java baseline matched after the Java deployment and Vercel cutover.
- An isolated invented member's outcome and the same persisted session survived an actual local JVM restart, deployment to Render and the Vercel cutover. The test tenant was removed afterwards. The assessment tenant's provided records were not given artificial contact outcomes.
- The original **16-test Java suite passed** with PostgreSQL. The public reviewer update passed **17 tests**, including workspace isolation, expiry, cleanup and storage limits: zero failures, errors or skips. The Java Docker image built successfully on Render; Docker was unavailable locally, so local testing used the packaged JAR.
- Final warmed Vercel lookup measurement: **30 sequential authenticated requests**, 114 golden members, no intentional competing load. From the India workstation, **end-to-end p95 was 550 ms**. The same 30 generated request IDs matched Render's structured logs, giving **Java handler p95 12 ms**, including session validation and database lookup, excluding network transit. Earlier direct-origin warm measurements were 602 ms end-to-end / 97 ms handler p95. These small warm tests do not validate the 5M-member target, cold starts, or a population-level SLO; the measured India end-to-end path exceeds 200 ms.
- Public requests for `.env.local` and ignored source-export paths returned 404. A scan of public Git history found no supplied source IDs, phone values or live database credentials. Production checks emitted aggregate results only.

## Local verification results

Before Java deployment, the full **15-test Java suite passed** against PostgreSQL with zero failures, errors or skips. A local Spring Boot HTTP run imported all four exports, verified four concurrent replays left values unchanged, and confirmed all 114 existing golden records matched the pre-port database baseline. A further regression test verifies password whitespace preservation. An invented outcome and the same authenticated session also survived a real local JVM process restart. Bulk source inserts replaced per-record SQL round trips after a local concurrent replay test exposed a lock wait timeout.

Thirty sequential authenticated local HTTP lookups against the remote US-East Neon database measured **p95 1,029 ms** from this India-based workstation. This includes remote database round trips and does **not** meet the 200 ms target. Production measurements must be reported separately; this small test does not establish 5M-member performance.

## Verification and operational limits

`./mvnw test` runs domain/privacy/password tests. With `DATABASE_URL` set, it additionally runs real PostgreSQL integration tests under isolated, invented tenants and cleans those tenants afterwards. Without it, database tests are skipped and do not count as verified. Existing assessment data is compared read-only by canonical hashes; payloads are never printed. Tests cover conservative matching/ambiguity, offset-aware and equal-time ordering, null preservation, claims/aliases, priority/exclusions, database concurrent replay and rollback, cross-tenant reads/writes, outcome retry/merge/restart durability, session expiration, health/readiness and sanitized failures. Optional `scripts/live-check.js` performs authenticated HTTP ingest/replay and 30 lookup samples using local files; it prints aggregate results only and can compare an ignored persistence baseline.

The small dataset does **not** validate the 5M-member target. Imports rebuild a tenant's materialized golden view in a serialized transaction, with bounded inputs and a hard capacity cap. This is intentionally an assessment implementation. See [ARCHITECTURE.md](ARCHITECTURE.md) for the proposed queued scaling design.

Structured application logs contain only generated request ID, fixed route name, allowlisted method, HTTP status and duration. Request bodies, query strings, arbitrary paths, headers, actors and exception messages are excluded. Framework/access logging is disabled. Responses use no-store and sanitized errors. Raw exports and credentials are excluded from source control and build contexts. Hosted platform access logs still require provider retention/access configuration; users must keep member values out of URLs.

Cut list: automatic nightly scheduler; vendor API client; distributed queue and backpressure implementation; large-scale incremental merge engine; manual match/consent adjudication; clinical code-set validation and reversals; SSO/MFA and production identity lifecycle; row-level security as defense in depth; comprehensive audit trail/merge decision UI; metrics endpoint; per-record dead-letter queue; external alert delivery; worklist UI. Raw source evidence and outcome actor/time history are retained, but they are not a complete compliance audit system.

## AI usage

I used OpenAI Codex to help implement the service, migrate the backend to Java 21 and Spring Boot, write tests and documentation, and configure deployment. I provided the requirements, selected the backend technology and agreed the hosting approach. I also manually tested the deployed API using Postman. AI helped identify data quirks and develop the matching, consent, claims and priority rules. I have documented those rules as assumptions wherever stakeholder confirmation was unavailable. The supplied exports and live credentials were kept out of the public repository. Public reviewer access uses separate workspaces with invented data, so the README can provide demo sign-in details without exposing the assessment records.
