# Veridian member feed: v1 → v2 mapping (synthetic)

This data is synthetic. v2 is delivered as change events. Each event carries `memberId`, `eventId` and `updatedAt`, plus only the blocks that changed.

| v1 field | v2 path | Notes |
|---|---|---|
| member_id | memberId | same values |
| first_name | demographics.givenName | |
| last_name | demographics.familyName | |
| sex | demographics.sex | |
| birth_year | demographics.birthYear | int |
| preferred_language | demographics.language | ISO code, e.g. `es`, `en` |
| phone | contact.phone | E.164, or null |
| care_manager | assignment.careManager | |
| risk_level | risk.tier | int 1–4 (1 = lowest) |
| open_gaps | gaps | array of measure codes |
| last_contact_at | lastContact.at | ISO 8601 UTC |
| last_contact_outcome | lastContact.outcome | |
| outreach_opt_out | consent.outreach | `granted` or `revoked` |
| enrollment_status | enrollment.status | |
| — | eventId | unique per event; redeliveries reuse it |
| — | updatedAt | source change time, UTC |

If a block is missing from an event, that block did not change.