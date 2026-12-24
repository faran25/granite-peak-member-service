package com.granitepeak;

import static com.granitepeak.Json.*;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.bouncycastle.crypto.generators.SCrypt;
import org.springframework.stereotype.Service;

@Service
class Auth {
  record Actor(String id, String tenant, String role, String tokenHash) {}

  final Database db;
  static final SecureRandom RANDOM = new SecureRandom();

  Auth(Database db) {
    this.db = db;
    bootstrap();
  }

  static String passwordHash(String password) {
    byte[] salt = new byte[16];
    RANDOM.nextBytes(salt);
    String s = HexFormat.of().formatHex(salt);
    return s
        + ":"
        + HexFormat.of()
            .formatHex(
                SCrypt.generate(
                    password.getBytes(StandardCharsets.UTF_8),
                    s.getBytes(StandardCharsets.UTF_8),
                    16384,
                    8,
                    1,
                    64));
  }

  static boolean verify(String password, String stored) {
    try {
      String[] parts = stored.split(":");
      return MessageDigest.isEqual(
          SCrypt.generate(
              password.getBytes(StandardCharsets.UTF_8),
              parts[0].getBytes(StandardCharsets.UTF_8),
              16384,
              8,
              1,
              64),
          HexFormat.of().parseHex(parts[1]));
    } catch (RuntimeException e) {
      return false;
    }
  }

  void bootstrap() {
    String tenant = System.getenv("BOOTSTRAP_TENANT"),
        actor = System.getenv("BOOTSTRAP_ACTOR"),
        password = System.getenv("BOOTSTRAP_PASSWORD");
    if (tenant == null && actor == null && password == null) return;
    if (tenant == null || actor == null || password == null || password.length() < 16)
      throw new IllegalStateException("Invalid bootstrap configuration");
    String role = System.getenv().getOrDefault("BOOTSTRAP_ROLE", "admin");
    if (!Set.of("admin", "manager").contains(role))
      throw new IllegalStateException("Invalid bootstrap role");
    db.tx.executeWithoutResult(
        s -> {
          db.jdbc.update("INSERT INTO tenants VALUES(?) ON CONFLICT DO NOTHING", tenant);
          db.jdbc.update(
              "INSERT INTO actors VALUES(?,?,?,?) ON CONFLICT(id) DO NOTHING",
              actor,
              tenant,
              passwordHash(password),
              role);
        });
  }

  Map<String, Object> login(String actor, String password) {
    var limits =
        db.jdbc.queryForMap(
            "INSERT INTO login_limits VALUES(?,1,now()+interval '15 minutes') ON CONFLICT(key) DO"
                + " UPDATE SET attempts=CASE WHEN login_limits.reset_at<now() THEN 1 ELSE"
                + " login_limits.attempts+1 END,reset_at=CASE WHEN login_limits.reset_at<now() THEN"
                + " now()+interval '15 minutes' ELSE login_limits.reset_at END RETURNING attempts",
            hash(actor));
    if (((Number) limits.get("attempts")).intValue() > (Sandbox.ACTOR.equals(actor) ? 20 : 10))
      throw new Problem(429, "login_rate_limited");
    if (Sandbox.ACTOR.equals(actor)) {
      if (!MessageDigest.isEqual(
          password.getBytes(StandardCharsets.UTF_8),
          Sandbox.PASSWORD.getBytes(StandardCharsets.UTF_8)))
        throw new Problem(401, "unauthorized");
      return new Sandbox(db).create();
    }
    var actors = db.jdbc.queryForList("SELECT * FROM actors WHERE id=?", actor);
    String stored =
        actors.isEmpty()
            ? "0".repeat(32) + ":" + "0".repeat(128)
            : str(actors.getFirst(), "password_hash");
    boolean valid = verify(password, stored);
    if (actors.isEmpty() || !valid) throw new Problem(401, "unauthorized");
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.jdbc.update(
        "INSERT INTO sessions VALUES(?,?,now(),now()+interval '8 hours')", hash(token), actor);
    return Map.of("token", token, "expires_in", 28800, "idle_timeout", 900);
  }

  Actor authenticate(String header) {
    if (header == null || !header.matches("Bearer [A-Za-z0-9_-]{43}"))
      throw new Problem(401, "unauthorized");
    String token = hash(header.substring(7));
    var rows =
        db.jdbc.queryForList(
            "UPDATE sessions s SET last_seen=now() FROM actors a WHERE s.actor=a.id AND"
                + " s.token_hash=? AND s.last_seen>now()-interval '15 minutes' AND"
                + " s.expires_at>now() RETURNING a.id,a.tenant,a.role",
            token);
    if (rows.isEmpty()) throw new Problem(401, "unauthorized");
    var a = rows.getFirst();
    return new Actor(str(a, "id"), str(a, "tenant"), str(a, "role"), token);
  }
}
