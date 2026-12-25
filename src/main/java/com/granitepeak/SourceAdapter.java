package com.granitepeak;

import static com.granitepeak.Json.*;

import java.util.*;

/** Converts vendor envelopes to the stable internal member contract. Null preserves evidence. */
final class SourceAdapter {
  @SuppressWarnings("unchecked")
  static Validation.Batch adapt(Map<String, Object> input) {
    String version = Validation.text(input, "schema_version", 10, true);
    if (!Set.of("1.0", "2.0").contains(version)) throw Problem.invalid();
    Validation.keys(
        input,
        version.equals("2.0")
            ? Set.of("schema_version", "delivered_at", "events", "kind", "feed")
            : Set.of("schema_version", "delivered_at", "data", "snapshot_date", "kind", "feed"));
    if (input.containsKey("feed") && !"veridian".equals(input.get("feed"))) throw Problem.invalid();
    if (input.containsKey("kind") && !"members".equals(input.get("kind"))) throw Problem.invalid();
    if (version.equals("2.0") && "false".equalsIgnoreCase(System.getenv("VERIDIAN_V2_ENABLED")))
      throw new Problem(503, "v2_intake_disabled");
    String delivered = Validation.time(input.get("delivered_at"));
    if (!(input.get(version.equals("2.0") ? "events" : "data") instanceof List<?> rows)
        || rows.isEmpty()
        || rows.size() > 200) throw Problem.invalid();
    List<Map<String, Object>> normalized = new ArrayList<>();
    for (Object item : rows) {
      if (!(item instanceof Map<?, ?>)) throw Problem.invalid();
      var raw = (Map<String, Object>) item;
      Map<String, Object> mapped = new HashMap<>();
      String eventTime = delivered;
      String eventId = null;
      if (version.equals("1.0")) {
        mapped.putAll(raw);
        if (mapped.get("open_gaps") instanceof String gaps)
          mapped.put(
              "open_gaps",
              Arrays.stream(gaps.split(";")).map(String::trim).filter(v -> !v.isEmpty()).toList());
      } else {
        Validation.keys(
            raw,
            Set.of(
                "memberId",
                "eventId",
                "updatedAt",
                "demographics",
                "contact",
                "assignment",
                "risk",
                "gaps",
                "lastContact",
                "consent",
                "enrollment"));
        mapped.put("member_id", Validation.text(raw, "memberId", 160, true));
        eventId = Validation.text(raw, "eventId", 160, true);
        eventTime = Validation.time(raw.get("updatedAt"));
        block(
            raw,
            "demographics",
            mapped,
            Map.of(
                "givenName",
                "first_name",
                "familyName",
                "last_name",
                "sex",
                "sex",
                "birthYear",
                "birth_year",
                "language",
                "preferred_language"));
        block(raw, "contact", mapped, Map.of("phone", "phone"));
        block(raw, "assignment", mapped, Map.of("careManager", "care_manager"));
        block(
            raw,
            "lastContact",
            mapped,
            Map.of("at", "last_contact_at", "outcome", "last_contact_outcome"));
        block(raw, "enrollment", mapped, Map.of("status", "enrollment_status"));
        Map<String, Object> special = new HashMap<>();
        block(raw, "risk", special, Map.of("tier", "tier"));
        if (special.get("tier") != null) {
          if (!(special.get("tier") instanceof Integer n) || n < 1 || n > 4)
            throw Problem.invalid();
          mapped.put("risk_level", List.of("Low", "Moderate", "High", "Very High").get(n - 1));
        }
        special.clear();
        block(raw, "consent", special, Map.of("outreach", "outreach"));
        if (special.get("outreach") != null) {
          if (!Set.of("granted", "revoked").contains(special.get("outreach")))
            throw Problem.invalid();
          mapped.put("outreach_opt_out", "revoked".equals(special.get("outreach")));
        }
        if (raw.containsKey("gaps")) mapped.put("open_gaps", raw.get("gaps"));
        if (mapped.get("preferred_language") != null) {
          String lang = str(mapped, "preferred_language");
          mapped.put(
              "preferred_language",
              Map.of("en", "English", "es", "Spanish", "ar", "Arabic").getOrDefault(lang, lang));
        }
      }
      boolean contactPresent = mapped.containsKey("last_contact_at");
      if (!contactPresent) mapped.put("last_contact_at", null);
      String snapshot =
          version.equals("1.0") && input.get("snapshot_date") != null
              ? Validation.date(input.get("snapshot_date"))
              : java.time.Instant.ofEpochMilli(Merge.millis(eventTime)).toString().substring(0, 10);
      var validated =
          new HashMap<>(
              Validation.ingest(
                      Map.of(
                          "kind",
                          "members",
                          "feed",
                          "veridian",
                          "snapshot_date",
                          snapshot,
                          "data",
                          List.of(mapped)))
                  .rows()
                  .getFirst());
      if (!contactPresent) validated.remove("last_contact_at");
      validated.put("_time", eventTime);
      validated.put("_version", version.equals("2.0") ? 2 : 1);
      if (eventId != null) validated.put("_event_id", eventId);
      normalized.add(validated);
    }
    return new Validation.Batch(
        "members",
        "veridian",
        normalized.stream().map(r -> str(r, "snapshot_date")).max(String::compareTo).orElse(null),
        normalized);
  }

  @SuppressWarnings("unchecked")
  static void block(
      Map<String, Object> raw, String name, Map<String, Object> out, Map<String, String> fields) {
    if (!raw.containsKey(name) || raw.get(name) == null) return;
    if (!(raw.get(name) instanceof Map<?, ?>)) throw Problem.invalid();
    var block = (Map<String, Object>) raw.get(name);
    Validation.keys(block, fields.keySet());
    block.forEach((k, v) -> out.put(fields.get(k), v));
  }
}
