package com.granitepeak;

import static com.granitepeak.Json.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class MergeTest {
  static Map<String, Object> member(String id) {
    return new HashMap<>(
        Map.ofEntries(
            Map.entry("member_id", id),
            Map.entry("first_name", "Robert"),
            Map.entry("last_name", "Invented"),
            Map.entry("birth_year", 1960),
            Map.entry("sex", "M"),
            Map.entry("phone", "2025550101"),
            Map.entry("care_manager", "Manager Test"),
            Map.entry("risk_level", "High"),
            Map.entry("open_gaps", List.of("EED", "GSD")),
            Map.entry("outreach_opt_out", false),
            Map.entry("enrollment_status", "active"),
            Map.entry("last_contact_at", "2026-12-01T10:00:00Z")));
  }

  static Map<String, Object> batch(List<Map<String, Object>> rows) {
    return Map.of(
        "kind", "members", "feed", "veridian", "snapshot_date", "2026-12-16", "data", rows);
  }

  static List<Merge.Event> events(Map<String, Object>... rows) {
    return Validation.ingest(batch(List.of(rows))).rows().stream()
        .map(r -> new Merge.Event("members", r))
        .toList();
  }

  @Test
  void normalizeConsentAndRequireTimestamp() {
    for (Object x : List.of("Y", "TRUE", 1, true)) assertTrue(Validation.consent(x));
    for (Object x : List.of("N", "no", "", 0, false)) assertFalse(Validation.consent(x));
    assertThrows(Problem.class, () -> Validation.consent("maybe"));
    var r = member("a");
    r.remove("last_contact_at");
    assertThrows(Problem.class, () -> events(r));
    r.put("last_contact_at", null);
    assertEquals(1, events(r).size());
  }

  @Test
  void strongNicknamesAndWeakAmbiguity() {
    var a = member("a");
    var b = member("b");
    b.put("first_name", "Bob");
    assertEquals(1, Merge.build(events(a, b), List.of()).members().size());
    b.put("phone", "bad");
    var r = Merge.build(events(a, b), List.of());
    assertEquals(2, r.members().size());
    assertTrue(r.members().stream().allMatch(m -> Boolean.TRUE.equals(m.get("review_required"))));
  }

  @Test
  void eventTimeTieBreakingAndNullPreservation() {
    var a = member("a");
    a.put("preferred_language", "Spanish");
    a.put("outreach_opt_out", true);
    a.put("enrollment_status", "pending");
    var b = member("a");
    b.put("last_contact_at", "2026-12-02T00:00:00Z");
    b.put("preferred_language", null);
    var c = member("b");
    c.put("first_name", "Bob");
    var es = events(a, b, c);
    var reversed = new ArrayList<>(es);
    Collections.reverse(reversed);
    var x = Merge.build(es, List.of());
    assertEquals(hash(x.members()), hash(Merge.build(reversed, List.of()).members()));
    var m = x.members().getFirst();
    assertEquals("Spanish", m.get("preferred_language"));
    assertEquals(true, m.get("outreach_opt_out"));
    assertEquals("pending", m.get("enrollment_status"));
  }

  @Test
  void comparesInstantsNotOffsetStrings() {
    var a = member("a");
    a.put("last_contact_at", "2026-12-02T03:00:00+05:30");
    a.put("care_manager", "older");
    var b = member("a");
    b.put("last_contact_at", "2026-12-01T23:00:00Z");
    b.put("care_manager", "newer");
    assertEquals(
        "newer", Merge.build(events(a, b), List.of()).members().getFirst().get("care_manager"));
  }

  @Test
  void claimAliasesUseServiceDateAndMappedGapOnly() {
    var a = member("a");
    var b = member("b");
    b.put("first_name", "Bob");
    var es = new ArrayList<>(events(a, b));
    es.add(
        new Merge.Event(
            "claims",
            Map.of(
                "member_id",
                "b",
                "code",
                "A1C-LAB",
                "service_date",
                "2026-12-17",
                "received_date",
                "2026-12-18")));
    es.add(
        new Merge.Event(
            "claims", Map.of("member_id", "a", "code", "EED", "service_date", "2026-12-15")));
    assertEquals(List.of("EED"), Merge.build(es, List.of()).members().getFirst().get("open_gaps"));
    Collections.reverse(es);
    assertEquals(List.of("EED"), Merge.build(es, List.of()).members().getFirst().get("open_gaps"));
  }

  @Test
  void unknownConsentAndDeceasedAreConservative() {
    var a = member("a");
    a.put("outreach_opt_out", null);
    a.put("enrollment_status", "deceased");
    var m = Merge.build(events(a), List.of()).members().getFirst();
    assertEquals(true, m.get("outreach_opt_out"));
    assertEquals("deceased", m.get("enrollment_status"));
    assertTrue(Merge.worklist(List.of(m), "Manager Test", Instant.now()).isEmpty());
  }

  @Test
  void conflictingHistoricalIdentitiesDoNotBridgePeople() {
    var a = member("a");
    var newer = member("a");
    newer.put("phone", "2025550102");
    var b = member("b");
    var c = member("c");
    c.put("phone", "2025550102");
    var r = Merge.build(events(a, newer, b, c), List.of());
    assertEquals(3, r.members().size());
    assertTrue(r.members().stream().allMatch(m -> Boolean.TRUE.equals(m.get("review_required"))));
  }

  @Test
  void deterministicPriorityAndExclusions() {
    var rows = new ArrayList<Map<String, Object>>();
    for (String id : List.of("b", "a", "c", "d", "e", "f", "g")) {
      var m = member(id);
      m.remove("member_id");
      m.put("id", id);
      m.put("review_required", false);
      m.put("last_contact_at", null);
      rows.add(m);
    }
    rows.get(2).put("risk_level", "Very High");
    rows.get(3).put("outreach_opt_out", true);
    rows.get(4).put("enrollment_status", "pending");
    rows.get(5).put("review_required", true);
    rows.get(6).put("last_contact_at", "2026-12-24T00:00:00Z");
    assertEquals(
        List.of("c", "a", "b", "g"),
        Merge.worklist(rows, "Manager Test", Instant.parse("2026-12-25T00:00:00Z")).stream()
            .map(m -> str(m, "id"))
            .toList());
  }
}
