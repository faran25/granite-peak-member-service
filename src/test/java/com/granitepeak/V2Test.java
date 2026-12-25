package com.granitepeak;

import static com.granitepeak.Json.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class V2Test {
  static Map<String, Object> base() {
    return MergeTest.member("a");
  }

  static List<Merge.Event> legacy() {
    return MergeTest.events(base());
  }

  static Merge.Event v2(String id, String time, Map<String, Object> changes) {
    var e = new HashMap<String, Object>(changes);
    e.put("memberId", id);
    e.put("eventId", "event-" + hash(e) + time);
    e.put("updatedAt", time);
    return new Merge.Event(
        "members",
        Validation.ingest(
                Map.of(
                    "schema_version",
                    "2.0",
                    "delivered_at",
                    "2026-12-23T12:00:00Z",
                    "events",
                    List.of(e)))
            .rows()
            .getFirst());
  }

  static Merge.Event v1(String time, Map<String, Object> fields) {
    return new Merge.Event(
        "members",
        Validation.ingest(
                Map.of("schema_version", "1.0", "delivered_at", time, "data", List.of(fields)))
            .rows()
            .getFirst());
  }

  static Map<String, Object> result(List<Merge.Event> events) {
    return Merge.build(events, List.of()).members().getFirst();
  }

  @Test
  void overlapSemicolonGapsNormalizeToArrays() {
    var m = base();
    m.put("open_gaps", "EED;GSD");
    assertEquals(List.of("EED", "GSD"), v1("2026-12-22T12:00:00Z", m).payload().get("open_gaps"));
  }

  @Test
  void partialAndNullPreserveExistingFields() {
    var es = new ArrayList<>(legacy());
    var phone = new HashMap<String, Object>();
    phone.put("phone", null);
    es.add(
        v2(
            "a",
            "2026-12-22T12:00:00Z",
            Map.of(
                "contact",
                phone,
                "assignment",
                Map.of("careManager", "New Manager"),
                "risk",
                Map.of("tier", 4))));
    var m = result(es);
    assertEquals("Robert", m.get("first_name"));
    assertEquals("2025550101", m.get("phone"));
    assertEquals("New Manager", m.get("care_manager"));
    assertEquals("Very High", m.get("risk_level"));
    assertEquals(List.of("EED", "GSD"), m.get("open_gaps"));
    assertTrue(m.keySet().stream().noneMatch(k -> k.startsWith("_")));
  }

  @Test
  void deliveredTimeAndV2TiePrecedenceAreOrderIndependent() {
    for (String delivered : List.of("2026-12-22T12:00:00Z", "2026-12-22T13:00:00Z")) {
      var es = new ArrayList<>(legacy());
      var r = base();
      r.put("care_manager", "V1 Manager");
      es.add(v1(delivered, r));
      es.add(
          v2(
              "a",
              "2026-12-22T12:00:00Z",
              Map.of("assignment", Map.of("careManager", "V2 Manager"))));
      String expected = delivered.contains("13:00") ? "V1 Manager" : "V2 Manager";
      assertEquals(expected, result(es).get("care_manager"));
      String before = hash(result(es));
      Collections.reverse(es);
      assertEquals(before, hash(result(es)));
    }
  }

  @Test
  void onlyStrictlyNewerV2GrantClearsRevocationAcrossAliases() {
    var original = base();
    original.put("outreach_opt_out", true);
    var alias = base();
    alias.put("member_id", "b");
    alias.put("first_name", "Bob");
    var es = new ArrayList<>(MergeTest.events(original, alias));
    es.add(v2("b", "2026-12-22T12:00:00Z", Map.of("consent", Map.of("outreach", "granted"))));
    assertEquals(false, result(es).get("outreach_opt_out"));
    var revoke = base();
    revoke.put("outreach_opt_out", true);
    es.add(v1("2026-12-22T13:00:00Z", revoke));
    assertEquals(true, result(es).get("outreach_opt_out"));
    es.add(v2("b", "2026-12-22T13:00:00Z", Map.of("consent", Map.of("outreach", "granted"))));
    assertEquals(true, result(es).get("outreach_opt_out"));
    es.add(v2("b", "2026-12-22T14:00:00Z", Map.of("consent", Map.of("outreach", "granted"))));
    assertEquals(false, result(es).get("outreach_opt_out"));
    Collections.reverse(es);
    assertEquals(false, result(es).get("outreach_opt_out"));
  }

  @Test
  void reprocessingPreservesPreviouslyMergedAliasesAfterPhoneChange() {
    var alias = base();
    alias.put("member_id", "b");
    alias.put("first_name", "Bob");
    var es = new ArrayList<>(MergeTest.events(base(), alias));
    var old = Merge.build(es, List.of());
    es.add(v2("a", "2026-12-22T12:00:00Z", Map.of("contact", Map.of("phone", "+12025550199"))));
    var current = Merge.build(es, List.of(), old.aliases());
    assertEquals(1, current.members().size());
    assertEquals(old.members().getFirst().get("id"), current.members().getFirst().get("id"));
    assertEquals("+12025550199", current.members().getFirst().get("phone"));
  }

  @Test
  void rejectsInvalidConsentRiskAndUnknownSchema() {
    assertThrows(
        Problem.class,
        () -> v2("a", "2026-12-22T12:00:00Z", Map.of("consent", Map.of("outreach", "unknown"))));
    assertThrows(
        Problem.class, () -> v2("a", "2026-12-22T12:00:00Z", Map.of("risk", Map.of("tier", 5))));
    assertThrows(Problem.class, () -> Validation.ingest(Map.of("schema_version", "3.0")));
  }
}
