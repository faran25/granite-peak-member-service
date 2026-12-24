package com.granitepeak;

import static com.granitepeak.Json.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.ClassPathResource;

/** Public credentials only create a fresh private-token workspace; they never resume one. */
final class Sandbox {
  static final String ACTOR = "reviewer-demo";
  static final String PASSWORD = "GranitePeak-Demo-2026";
  final Database db;

  Sandbox(Database db) {
    this.db = db;
  }

  void cleanupExpired() {
    String expired = "SELECT tenant FROM demo_workspaces WHERE expires_at<=now()";
    for (String tenant : db.jdbc.queryForList(expired + " ORDER BY tenant", String.class))
      db.lock(tenant);
    db.jdbc.update(
        "DELETE FROM sessions WHERE actor IN (SELECT id FROM actors WHERE tenant IN ("
            + expired
            + "))");
    for (String table :
        List.of(
            "outcomes",
            "aliases",
            "golden_redirects",
            "members",
            "source_events",
            "ingest_status",
            "actors"))
      db.jdbc.update("DELETE FROM " + table + " WHERE tenant IN (" + expired + ")");
    db.jdbc.update("DELETE FROM tenants WHERE id IN (" + expired + ")");
  }

  Map<String, Object> create() {
    return db.tx.execute(
        status -> {
          db.jdbc.queryForList("SELECT pg_advisory_xact_lock(10102)");
          cleanupExpired();
          if (db.jdbc.queryForObject("SELECT count(*) FROM demo_workspaces", Integer.class) >= 20)
            throw new Problem(429, "demo_capacity_reached");
          String tenant = "demo-" + UUID.randomUUID(), actor = "demo-actor-" + UUID.randomUUID();
          db.jdbc.update("INSERT INTO tenants VALUES(?)", tenant);
          db.jdbc.update("INSERT INTO demo_workspaces VALUES(?,now()+interval '1 hour')", tenant);
          db.jdbc.update(
              "INSERT INTO actors VALUES(?,?,?,?)",
              actor,
              tenant,
              Auth.passwordHash(UUID.randomUUID().toString()),
              "admin");
          for (String file : List.of("members.json", "claims.json")) {
            try {
              db.ingest(
                  tenant,
                  Validation.ingest(
                      object(
                          new ClassPathResource("demo/" + file)
                              .getContentAsString(StandardCharsets.UTF_8))));
            } catch (java.io.IOException e) {
              throw new IllegalStateException("Demo fixtures unavailable");
            }
          }
          byte[] bytes = new byte[32];
          Auth.RANDOM.nextBytes(bytes);
          String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
          db.jdbc.update(
              "INSERT INTO sessions VALUES(?,?,now(),now()+interval '1 hour')", hash(token), actor);
          return Map.of("token", token, "expires_in", 3600, "idle_timeout", 900, "demo", true);
        });
  }
}
