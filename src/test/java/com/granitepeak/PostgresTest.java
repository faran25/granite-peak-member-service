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
    var rebuilt = Merge.build(events, local);
    assertTrue(
        hash(stored).equals(hash(rebuilt.members())),
        "Java rebuild differs from preserved database values");
    assertEquals(114, stored.size());
  }
}
