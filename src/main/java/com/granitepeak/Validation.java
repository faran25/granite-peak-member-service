package com.granitepeak;

import static com.granitepeak.Json.*;

import java.time.*;
import java.util.*;

final class Validation {
  static final Set<String> MEASURES = Set.of("EED", "GSD", "BCS-E");
  static final Set<String> FIELDS =
      Set.of(
          "member_id",
          "first_name",
          "last_name",
          "birth_year",
          "sex",
          "phone",
          "preferred_language",
          "care_manager",
          "risk_level",
          "open_gaps",
          "outreach_opt_out",
          "enrollment_status",
          "last_contact_at",
          "last_contact_outcome");

  static void keys(Map<String, Object> m, Set<String> allowed) {
    if (!allowed.containsAll(m.keySet())) throw Problem.invalid();
  }

  static String text(Map<String, Object> m, String k, int max, boolean required) {
    Object x = m.get(k);
    if (x == null) {
      if (required) throw Problem.invalid();
      return null;
    }
    if (!(x instanceof String s) || s.trim().isEmpty() || s.length() > max) throw Problem.invalid();
    return s.trim();
  }

  static String date(Object o) {
    if (!(o instanceof String s) || !s.matches("\\d{4}-\\d{2}-\\d{2}")) throw Problem.invalid();
    try {
      if (!LocalDate.parse(s).toString().equals(s)) throw Problem.invalid();
      return s;
    } catch (DateTimeException e) {
      throw Problem.invalid();
    }
  }

  static String time(Object o) {
    if (!(o instanceof String s) || !s.contains("T")) throw Problem.invalid();
    try {
      OffsetDateTime.parse(s);
      return s;
    } catch (DateTimeException e) {
      throw Problem.invalid();
    }
  }

  static Boolean consent(Object v) {
    if (v == null) return null;
    String s = v.toString().trim().toLowerCase(Locale.ROOT);
    if (Set.of("true", "1", "y", "yes").contains(s)) return true;
    if (Set.of("false", "0", "n", "no", "").contains(s)) return false;
    throw Problem.invalid();
  }

  static void enumeration(Map<String, Object> m, String k, Set<String> values) {
    if (m.get(k) != null && !values.contains(m.get(k))) throw Problem.invalid();
  }

  record Batch(String kind, String feed, String snapshot, List<Map<String, Object>> rows) {}

  @SuppressWarnings("unchecked")
  static Batch ingest(Map<String, Object> input) {
    if (input.containsKey("schema_version")) return SourceAdapter.adapt(input);
    String kind = text(input, "kind", 20, true);
    if (!Set.of("members", "claims").contains(kind)) throw Problem.invalid();
    keys(
        input,
        kind.equals("members")
            ? Set.of("kind", "feed", "snapshot_date", "data")
            : Set.of("kind", "feed", "data"));
    if (!"veridian".equals(input.get("feed"))) throw Problem.invalid();
    String snapshot = kind.equals("members") ? date(input.get("snapshot_date")) : null;
    if (!(input.get("data") instanceof List<?> list) || list.isEmpty() || list.size() > 200)
      throw Problem.invalid();
    List<Map<String, Object>> rows = new ArrayList<>();
    for (Object raw : list) {
      if (!(raw instanceof Map<?, ?>)) throw Problem.invalid();
      Map<String, Object> r = new HashMap<>((Map<String, Object>) raw);
      keys(
          r,
          kind.equals("members")
              ? FIELDS
              : Set.of("member_id", "code", "service_date", "received_date", "note"));
      r.put("member_id", text(r, "member_id", 160, true));
      if (kind.equals("members")) {
        for (String k :
            List.of(
                "first_name",
                "last_name",
                "sex",
                "preferred_language",
                "care_manager",
                "last_contact_outcome")) if (r.get(k) != null) r.put(k, text(r, k, 160, false));
        if (r.get("phone") != null
            && (!(r.get("phone") instanceof String) || str(r, "phone").length() > 80))
          throw Problem.invalid();
        if (r.get("birth_year") != null
            && (!(r.get("birth_year") instanceof Integer n) || n < 1900 || n > 2026))
          throw Problem.invalid();
        enumeration(r, "risk_level", Set.of("Low", "Moderate", "High", "Very High"));
        enumeration(r, "enrollment_status", Set.of("active", "pending", "deceased"));
        if (!r.containsKey("last_contact_at")) throw Problem.invalid();
        if (r.get("last_contact_at") != null) time(r.get("last_contact_at"));
        if (r.containsKey("outreach_opt_out"))
          r.put("outreach_opt_out", consent(r.get("outreach_opt_out")));
        if (r.get("open_gaps") != null) {
          if (!(r.get("open_gaps") instanceof List<?> gaps)
              || gaps.size() > 3
              || !MEASURES.containsAll(gaps)) throw Problem.invalid();
          r.put("open_gaps", gaps(r.get("open_gaps")));
        }
        r.put("snapshot_date", snapshot);
      } else {
        r.put("code", text(r, "code", 160, true));
        String service = date(r.get("service_date")), received = date(r.get("received_date"));
        if (service.compareTo(received) > 0) throw Problem.invalid();
        if (r.get("note") != null
            && (!(r.get("note") instanceof String) || str(r, "note").length() > 2000))
          throw Problem.invalid();
      }
      rows.add(r);
    }
    return new Batch(kind, "veridian", snapshot, rows);
  }

  static List<String> gaps(Object x) {
    return new TreeSet<>(Json.strings(x)).stream().toList();
  }
}
