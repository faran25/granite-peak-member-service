package com.granitepeak;

import static com.granitepeak.Json.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.zaxxer.hikari.HikariDataSource;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PostgresTest {
  static Database db;
  static HikariDataSource ds;
  static Auth auth;
  static MockMvc mvc;
  String tenant, other, actor, otherActor, token, otherToken;

  @BeforeAll
  static void setup() {
    assumeTrue(
        System.getenv("DATABASE_URL") != null, "Set DATABASE_URL for PostgreSQL integration tests");
    ds = (HikariDataSource) new Application().dataSource();
    db = new Database(ds);
    auth = new Auth(db);
    mvc =
        MockMvcBuilders.standaloneSetup(new Api(db, auth), new Admin())
            .setControllerAdvice(new Errors())
            .addFilters(new PrivacyFilter(auth))
            .build();
  }

  @AfterAll
  static void close() {
    if (ds != null) ds.close();
  }

  @BeforeEach
  void before() {
    tenant = "qa-" + UUID.randomUUID();
    other = "qa-" + UUID.randomUUID();
    actor = tenant + "-admin";
    otherActor = other + "-admin";
    for (String t : List.of(tenant, other)) {
      db.jdbc.update("INSERT INTO tenants VALUES(?)", t);
      db.jdbc.update(
          "INSERT INTO actors VALUES(?,?,?,?)",
          t + "-admin",
          t,
          Auth.passwordHash("invented-password-123"),
          "admin");
    }
    token = str(auth.login(actor, "invented-password-123"), "token");
    otherToken = str(auth.login(otherActor, "invented-password-123"), "token");
  }

  @AfterEach
  void cleanup() {
    for (String t : List.of(tenant, other)) {
      db.jdbc.update("DELETE FROM sessions WHERE actor=?", t + "-admin");
      for (String table :
          List.of(
              "outcomes",
              "aliases",
              "golden_redirects",
              "members",
              "source_events",
              "ingest_status",
              "actors")) db.jdbc.update("DELETE FROM " + table + " WHERE tenant=?", t);
      db.jdbc.update("DELETE FROM tenants WHERE id=?", t);
      db.jdbc.update("DELETE FROM login_limits WHERE key=?", hash(t + "-admin"));
    }
  }

  Map<String, Object> call(String path, Object body, String t, int expected) throws Exception {
    var r =
        mvc.perform(
                post("/v1/" + path)
                    .header("Authorization", "Bearer " + t)
                    .contentType("application/json")
                    .content(write(body)))
            .andReturn()
            .getResponse();
    assertEquals(expected, r.getStatus(), "Unexpected API status");
    return r.getContentAsString().isEmpty() ? Map.of() : object(r.getContentAsString());
  }

  Validation.Batch input() {
    return Validation.ingest(MergeTest.batch(List.of(MergeTest.member("invented-a"))));
  }

  @Test
  void v2DatabaseReplayConflictAndExistingAliasPreservation() throws Exception {
    var alias = MergeTest.member("b");
    alias.put("first_name", "Bob");
    db.ingest(
        tenant, Validation.ingest(MergeTest.batch(List.of(MergeTest.member("invented-a"), alias))));
    String old = str(db.lookup(tenant, "b"), "id");
    var event =
        Map.of(
            "memberId",
            "invented-a",
            "eventId",
            "invented-event-1",
            "updatedAt",
            "2026-12-22T12:00:00Z",
            "contact",
            Map.of("phone", "+12025550199"),
            "assignment",
            Map.of("careManager", "New Manager"));
    var envelope =
        Map.of(
            "schema_version",
            "2.0",
            "delivered_at",
            "2026-12-23T12:00:00Z",
            "events",
            List.of(event, event));
    var parsed = Validation.ingest(envelope);
    assertEquals(1, db.ingest(tenant, parsed).get("inserted_events"));
    assertEquals(0, db.ingest(tenant, parsed).get("inserted_events"));
    assertEquals(1, db.members(tenant).size());
    assertEquals(old, db.lookup(tenant, "b").get("id"));
    assertEquals("New Manager", db.lookup(tenant, "b").get("care_manager"));
    String before = hash(db.members(tenant));
    var conflicting = new HashMap<String, Object>(event);
    conflicting.put("assignment", Map.of("careManager", "Conflicting Manager"));
    var conflict =
        Validation.ingest(
            Map.of(
                "schema_version",
                "2.0",
                "delivered_at",
                "2026-12-23T12:00:00Z",
                "events",
                List.of(conflicting)));
    assertThrows(Problem.class, () -> db.ingest(tenant, conflict));
    assertEquals(before, hash(db.members(tenant)));
    db.ingest(other, parsed);
    assertEquals(1, db.members(other).size());
    call("reprocess", Map.of(), token, 200);
    assertEquals(before, hash(db.members(tenant)));
  }

  @Test
  void publicDemoCredentialsCreateIsolatedBoundedExpiringWorkspaces() throws Exception {
    int protectedCount = db.members("granite-peak").size();
    var first = auth.login(Sandbox.ACTOR, Sandbox.PASSWORD);
    var second = auth.login(Sandbox.ACTOR, Sandbox.PASSWORD);
    String firstToken = str(first, "token"), secondToken = str(second, "token");
    var a = auth.authenticate("Bearer " + firstToken);
    var b = auth.authenticate("Bearer " + secondToken);
    try {
      assertFalse(a.tenant().equals(b.tenant()), "Public sign-ins must never share a workspace");
      assertEquals(3600, first.get("expires_in"));
      assertEquals(6, db.members(a.tenant()).size());
      assertEquals(
          2,
          Merge.worklist(db.members(a.tenant()), "Review Manager", java.time.Instant.now()).size());
      assertEquals(List.of("EED"), db.lookup(a.tenant(), "REV-001").get("open_gaps"));
      assertTrue(
          db.lookup(a.tenant(), "REV-001")
              .get("id")
              .equals(db.lookup(a.tenant(), "REV-002").get("id")));
      String requestId = UUID.randomUUID().toString();
      call(
          "outcomes",
          Map.of("member_id", "REV-003", "outcome", "reached", "request_id", requestId),
          firstToken,
          201);
      assertEquals(
          0,
          ((List<?>)
                  call("outcomes/history", Map.of("member_id", "REV-003"), secondToken, 200)
                      .get("data"))
              .size());
      var unique = MergeTest.member("ONLY-IN-FIRST-WORKSPACE");
      unique.put("first_name", "Unique");
      unique.put("phone", "2025550198");
      call("ingest", MergeTest.batch(List.of(unique)), firstToken, 200);
      call("members/lookup", Map.of("id", "ONLY-IN-FIRST-WORKSPACE"), secondToken, 404);
      var protectedIds =
          db.jdbc.queryForList(
              "SELECT source_id FROM aliases WHERE tenant=? ORDER BY source_id LIMIT 1",
              String.class,
              "granite-peak");
      if (!protectedIds.isEmpty())
        call("members/lookup", Map.of("id", protectedIds.getFirst()), firstToken, 404);
      int before =
          db.jdbc.queryForObject(
              "SELECT count(*) FROM source_events WHERE tenant=?", Integer.class, a.tenant());
      var tooMany = new ArrayList<Map<String, Object>>();
      for (int i = 0; i < 200; i++) tooMany.add(MergeTest.member("CAP-" + i));
      call("ingest", MergeTest.batch(tooMany), firstToken, 409);
      assertEquals(
          before,
          db.jdbc.queryForObject(
              "SELECT count(*) FROM source_events WHERE tenant=?", Integer.class, a.tenant()));
      String golden = str(db.lookup(a.tenant(), "REV-003"), "id");
      db.jdbc.update(
          "INSERT INTO outcomes SELECT 'cap-'||n,?,?,?,?,'reached',now() FROM generate_series(1,99)"
              + " n",
          a.tenant(),
          golden,
          "REV-003",
          a.id());
      call(
          "outcomes",
          Map.of(
              "member_id",
              "REV-003",
              "outcome",
              "reached",
              "request_id",
              UUID.randomUUID().toString()),
          firstToken,
          409);
      // Expired workspaces lose their sessions and are cleaned without touching the private tenant.
      db.jdbc.update(
          "UPDATE demo_workspaces SET expires_at=now()-interval '1 second' WHERE tenant=?",
          a.tenant());
      db.tx.executeWithoutResult(status -> new Sandbox(db).cleanupExpired());
      call("status", Map.of(), firstToken, 401);
      assertEquals(protectedCount, db.members("granite-peak").size());
      assertEquals(6, db.members(b.tenant()).size());
    } finally {
      db.jdbc.update(
          "UPDATE demo_workspaces SET expires_at=now()-interval '1 second' WHERE tenant IN (?,?)",
          a.tenant(),
          b.tenant());
      db.tx.executeWithoutResult(status -> new Sandbox(db).cleanupExpired());
    }
  }

  @Test
  void concurrentReplayAndRollback() throws Exception {
    var executor = Executors.newFixedThreadPool(3);
    try {
      List<Callable<Map<String, Object>>> tasks =
          List.of(
              () -> db.ingest(tenant, input()),
              () -> db.ingest(tenant, input()),
              () -> db.ingest(tenant, input()));
      var results = executor.invokeAll(tasks);
      int inserted = 0;
      for (var r : results) inserted += ((Number) r.get().get("inserted_events")).intValue();
      assertEquals(1, inserted);
      assertEquals(1, db.members(tenant).size());
      String before = hash(db.members(tenant));
      db.ingest(tenant, input());
      assertTrue(before.equals(hash(db.members(tenant))), "Replay changed values");
    } finally {
      executor.shutdownNow();
    }
    var bad = new ArrayList<Map<String, Object>>();
    bad.add(MergeTest.member("new-invented"));
    bad.add(null);
    assertThrows(
        RuntimeException.class,
        () -> db.ingest(tenant, new Validation.Batch("members", "veridian", "2026-12-16", bad)));
    assertEquals(
        1,
        db.jdbc.queryForObject(
            "SELECT count(*) FROM source_events WHERE tenant=?", Integer.class, tenant));
  }

  @Test
  void tenantIsolationAndDurableOutcomesAfterMerge() throws Exception {
    db.ingest(tenant, input());
    call("members/lookup", Map.of("id", "invented-a"), otherToken, 404);
    String outcomeId = UUID.randomUUID().toString();
    var outcome = Map.of("member_id", "invented-a", "outcome", "reached", "request_id", outcomeId);
    call("outcomes", outcome, otherToken, 404);
    call("outcomes", outcome, token, 201);
    call("outcomes", outcome, token, 201);
    var b = MergeTest.member("0-invented");
    b.put("first_name", "Bob");
    String oldId = str(db.lookup(tenant, "invented-a"), "id");
    db.ingest(tenant, Validation.ingest(MergeTest.batch(List.of(b))));
    assertEquals(1, db.members(tenant).size());
    assertTrue(
        db.lookup(tenant, oldId).get("id").equals(db.lookup(tenant, "0-invented").get("id")),
        "Old golden ID lost redirect");
    assertEquals("reached", db.lookup(tenant, "invented-a").get("last_contact_outcome"));
    var restarted = new Database(ds);
    assertEquals(
        1,
        restarted.jdbc.queryForObject(
            "SELECT count(*) FROM outcomes WHERE tenant=?", Integer.class, tenant));
    var history = call("outcomes/history", Map.of("member_id", "0-invented"), token, 200);
    assertEquals(1, ((List<?>) history.get("data")).size());
    var search =
        call(
            "members/search",
            Map.of("care_manager", "Manager Test", "measure", "GSD"),
            otherToken,
            200);
    assertTrue(((List<?>) search.get("data")).isEmpty());
    call("ingest", Map.of("tenant", tenant), otherToken, 400);
  }

  @Test
  void claimsSearchWorklistAndNonContactableWrites() throws Exception {
    db.ingest(tenant, input());
    call(
        "ingest",
        Map.of(
            "kind",
            "claims",
            "feed",
            "veridian",
            "data",
            List.of(
                Map.of(
                    "member_id",
                    "invented-a",
                    "code",
                    "GSD",
                    "service_date",
                    "2026-12-17",
                    "received_date",
                    "2026-12-18"))),
        token,
        200);
    assertEquals(List.of("EED"), db.lookup(tenant, "invented-a").get("open_gaps"));
    assertEquals(
        1,
        ((List<?>)
                call(
                        "members/search",
                        Map.of("care_manager", "Manager Test", "measure", "EED"),
                        token,
                        200)
                    .get("data"))
            .size());
    assertEquals(
        1,
        ((List<?>) call("worklist", Map.of("care_manager", "Manager Test"), token, 200).get("data"))
            .size());
    var opted = MergeTest.member("invented-a");
    opted.put("outreach_opt_out", "Y");
    call("ingest", MergeTest.batch(List.of(opted)), token, 200);
    assertEquals(
        0,
        ((List<?>) call("worklist", Map.of("care_manager", "Manager Test"), token, 200).get("data"))
            .size());
    call(
        "outcomes",
        Map.of(
            "member_id",
            "invented-a",
            "outcome",
            "reached",
            "request_id",
            UUID.randomUUID().toString()),
        token,
        409);
  }

  @Test
  void sessionTimeoutSanitizedFailuresAndHealth() throws Exception {
    var r = call("ingest", Map.of("sensitive", "DO_NOT_LOG"), token, 400);
    assertFalse(write(r).contains("DO_NOT_LOG"));
    assertEquals(true, call("status", Map.of(), token, 200).get("failed"));
    assertEquals(200, mvc.perform(get("/health")).andReturn().getResponse().getStatus());
    assertEquals(200, mvc.perform(get("/ready")).andReturn().getResponse().getStatus());
    db.jdbc.update(
        "UPDATE sessions SET last_seen=now()-interval '16 minutes' WHERE actor=?", actor);
    call("status", Map.of(), token, 401);
    call("logout", Map.of(), otherToken, 204);
    call("status", Map.of(), otherToken, 401);
  }

  @Test
  void existingAssessmentDataHasIdenticalGoldenValues() {
    String assessment = "granite-peak";
    var stored = db.members(assessment);
    assumeFalse(stored.isEmpty());
    var events =
        db.jdbc.query(
            "SELECT kind,payload FROM source_events WHERE tenant=?",
            (r, n) -> new Merge.Event(r.getString(1), object(r.getString(2))),
            assessment);
    var local = db.jdbc.queryForList("SELECT * FROM outcomes WHERE tenant=?", assessment);
    Map<String, String> aliases = new HashMap<>();
    db.jdbc
        .queryForList("SELECT source_id,member_id FROM aliases WHERE tenant=?", assessment)
        .forEach(r -> aliases.put(str(r, "source_id"), str(r, "member_id")));
    var rebuilt = Merge.build(events, local, aliases);
    assertTrue(
        hash(stored).equals(hash(rebuilt.members())),
        "Java rebuild differs from preserved database values");
    assertFalse(stored.isEmpty());
  }
}
