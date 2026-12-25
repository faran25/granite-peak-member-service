package com.granitepeak;

import static com.granitepeak.Json.*;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.*;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
class Api {
  final Database db;
  final Auth auth;

  Api(Database db, Auth auth) {
    this.db = db;
    this.auth = auth;
  }

  static Auth.Actor actor(HttpServletRequest req) {
    return (Auth.Actor) req.getAttribute("actor");
  }

  static void admin(Auth.Actor a) {
    if (!a.role().equals("admin")) throw new Problem(403, "forbidden");
  }

  @GetMapping("/health")
  Map<String, Object> health() {
    return Map.of("status", "ok");
  }

  @GetMapping("/ready")
  Map<String, Object> ready() {
    try {
      if (!Boolean.TRUE.equals(
          db.jdbc.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM schema_migrations WHERE version=5)", Boolean.class)))
        throw new IllegalStateException();
      return Map.of("status", "ready");
    } catch (Exception e) {
      throw new Problem(503, "not_ready");
    }
  }

  @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
  String home() {
    return "<!doctype html><html lang=en><meta charset=utf-8><meta name=viewport"
               + " content=width=device-width><title>Granite Peak"
               + " status</title><style>body{font:18px system-ui;max-width:760px;margin:10vh"
               + " auto;padding:24px;background:#f3f5f2;color:#173d36}a{color:#246853}</style><small>GRANITE"
               + " PEAK COMMUNITY HEALTH PLAN</small><h1>Member ingest &amp; merge"
               + " service</h1><p>Java 21 · Spring Boot · PostgreSQL</p><p><a"
               + " href=/health>Health</a> · <a href=/ready>Database readiness</a> · <a"
               + " href=/admin>Administrator status</a> · <a"
               + " href=https://github.com/faran25/granite-peak-member-service>Documentation</a></p><p>Member"
               + " endpoints require an authenticated session.</p></html>";
  }

  @PostMapping("/v1/session")
  Map<String, Object> session(@RequestBody Map<String, Object> body) {
    Validation.keys(body, Set.of("actor", "password"));
    if (!(body.get("password") instanceof String password)
        || password.isEmpty()
        || password.length() > 256) throw Problem.invalid();
    return auth.login(Validation.text(body, "actor", 160, true), password);
  }

  @PostMapping("/v1/logout")
  @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
  void logout(HttpServletRequest req) {
    db.jdbc.update("DELETE FROM sessions WHERE token_hash=?", actor(req).tokenHash());
  }

  @PostMapping("/v1/ingest")
  Map<String, Object> ingest(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    var a = actor(req);
    admin(a);
    Validation.Batch b;
    try {
      b = Validation.ingest(body);
    } catch (Problem e) {
      db.failure(a.tenant(), "invalid_ingest");
      throw e;
    }
    return db.ingest(a.tenant(), b);
  }

  @PostMapping("/v1/reprocess")
  Map<String, Object> reprocess(HttpServletRequest req) {
    var a = actor(req);
    admin(a);
    return db.tx.execute(
        status -> {
          db.lock(a.tenant());
          return Map.of("members", db.rebuild(a.tenant()));
        });
  }

  @PostMapping("/v1/members/lookup")
  Map<String, Object> lookup(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    Validation.keys(body, Set.of("id"));
    return db.lookup(actor(req).tenant(), Validation.text(body, "id", 160, true));
  }

  @PostMapping("/v1/members/search")
  Map<String, Object> search(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    Validation.keys(body, Set.of("care_manager", "measure", "limit", "offset"));
    String manager = Validation.text(body, "care_manager", 160, true),
        measure = Validation.text(body, "measure", 20, true);
    if (!Validation.MEASURES.contains(measure)) throw Problem.invalid();
    int limit = integer(body, "limit", 50, 1, 100), offset = integer(body, "offset", 0, 0, 2000);
    var rows =
        db.jdbc.query(
            "SELECT data FROM members WHERE tenant=? AND data->>'care_manager'=? AND"
                + " (data->'open_gaps') ?? ? ORDER BY id LIMIT ? OFFSET ?",
            (r, n) -> object(r.getString(1)),
            actor(req).tenant(),
            manager,
            measure,
            limit,
            offset);
    return Map.of("data", rows, "limit", limit, "offset", offset);
  }

  static int integer(Map<String, Object> body, String field, int fallback, int min, int max) {
    Object x = body.get(field);
    if (x == null) return fallback;
    if (!(x instanceof Integer n) || n < min || n > max) throw Problem.invalid();
    return n;
  }

  @PostMapping("/v1/worklist")
  Map<String, Object> worklist(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    Validation.keys(body, Set.of("care_manager"));
    String manager = Validation.text(body, "care_manager", 160, true);
    Instant now = Instant.now();
    var rows =
        db.jdbc.query(
            "SELECT data FROM members WHERE tenant=? AND data->>'care_manager'=?",
            (r, n) -> object(r.getString(1)),
            actor(req).tenant(),
            manager);
    return Map.of("as_of", now.toString(), "data", Merge.worklist(rows, manager, now));
  }

  @PostMapping("/v1/outcomes")
  @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
  Map<String, Object> outcome(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    Validation.keys(body, Set.of("member_id", "outcome", "request_id"));
    String member = Validation.text(body, "member_id", 160, true),
        outcome = Validation.text(body, "outcome", 40, true),
        id = Validation.text(body, "request_id", 36, true);
    if (!Set.of("reached", "no_answer", "voicemail", "declined", "wrong_number").contains(outcome))
      throw Problem.invalid();
    try {
      if (!UUID.fromString(id).toString().equals(id)) throw Problem.invalid();
    } catch (IllegalArgumentException e) {
      throw Problem.invalid();
    }
    var a = actor(req);
    return db.tx.execute(
        status -> {
          db.lock(a.tenant());
          var m = db.lookup(a.tenant(), member);
          var existing =
              db.jdbc.queryForList(
                  "SELECT * FROM outcomes WHERE id=? AND tenant=?", id, a.tenant());
          if (!existing.isEmpty()) {
            var o = existing.getFirst();
            if (!str(o, "member_id").equals(m.get("id"))
                || !str(o, "outcome").equals(outcome)
                || !str(o, "actor").equals(a.id())) throw new Problem(409, "idempotency_conflict");
            return Map.of("id", id);
          }
          if (Boolean.TRUE.equals(m.get("outreach_opt_out"))
              || !"active".equals(m.get("enrollment_status"))
              || Boolean.TRUE.equals(m.get("review_required")))
            throw new Problem(409, "not_contactable");
          if (a.tenant().startsWith("demo-")
              && db.jdbc.queryForObject(
                      "SELECT count(*) FROM outcomes WHERE tenant=?", Integer.class, a.tenant())
                  >= 100) throw new Problem(409, "demo_outcome_capacity_exceeded");
          db.jdbc.update(
              "INSERT INTO outcomes VALUES(?,?,?,?,?,?,now())",
              id,
              a.tenant(),
              m.get("id"),
              strings(m.get("source_ids")).getFirst(),
              a.id(),
              outcome);
          db.rebuild(a.tenant());
          return Map.of("id", id);
        });
  }

  @PostMapping("/v1/outcomes/history")
  Map<String, Object> history(@RequestBody Map<String, Object> body, HttpServletRequest req) {
    Validation.keys(body, Set.of("member_id"));
    var a = actor(req);
    var m = db.lookup(a.tenant(), Validation.text(body, "member_id", 160, true));
    return Map.of(
        "data",
        db.jdbc.queryForList(
            "SELECT id,actor,outcome,occurred_at FROM outcomes WHERE tenant=? AND member_id=? ORDER"
                + " BY occurred_at,id",
            a.tenant(),
            m.get("id")));
  }

  @PostMapping("/v1/status")
  Map<String, Object> status(HttpServletRequest req) {
    var a = actor(req);
    admin(a);
    var rows =
        db.jdbc.queryForList(
            "SELECT last_success,last_failure,snapshot_date,error_code FROM ingest_status WHERE"
                + " tenant=?",
            a.tenant());
    Map<String, Object> s = rows.isEmpty() ? new HashMap<>() : new HashMap<>(rows.getFirst());
    s.put(
        "stale",
        s.get("last_success") == null
            || System.currentTimeMillis() - Merge.millis(s.get("last_success")) > 86400000);
    s.put("failed", s.get("error_code") != null);
    return s;
  }
}
