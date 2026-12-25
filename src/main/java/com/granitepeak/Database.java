package com.granitepeak;

import static com.granitepeak.Json.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class Database {
  final JdbcTemplate jdbc;
  final TransactionTemplate tx;

  Database(DataSource ds) {
    jdbc = new JdbcTemplate(ds);
    jdbc.setQueryTimeout(15);
    tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    tx.setTimeout(50);
    migrate();
  }

  void migrate() {
    tx.executeWithoutResult(
        status -> {
          jdbc.execute("SELECT pg_advisory_xact_lock(10101)");
          for (int i = 1; i <= 5; i++) {
            boolean exists =
                jdbc.queryForObject(
                    "SELECT to_regclass('schema_migrations') IS NOT NULL", Boolean.class);
            if (exists
                && Boolean.TRUE.equals(
                    jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM schema_migrations WHERE version=?)",
                        Boolean.class,
                        i))) continue;
            String name =
                List.of(
                        "001_initial.sql",
                        "002_auth_limits_redirects.sql",
                        "003_outcome_tenant_key.sql",
                        "004_demo_workspaces.sql",
                        "005_v2_event_identity.sql")
                    .get(i - 1);
            try {
              jdbc.execute(
                  new ClassPathResource("migrations/" + name)
                      .getContentAsString(StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
              throw new IllegalStateException("Migration unavailable");
            }
          }
        });
  }

  void lock(String tenant) {
    jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", tenant);
  }

  List<Map<String, Object>> members(String tenant) {
    return jdbc.query(
        "SELECT data FROM members WHERE tenant=? ORDER BY id",
        (r, n) -> object(r.getString(1)),
        tenant);
  }

  Map<String, Object> lookup(String tenant, String id) {
    var rows =
        jdbc.query(
            "SELECT m.data FROM members m WHERE m.tenant=? AND (m.id=? OR m.id=(SELECT member_id"
                + " FROM aliases WHERE tenant=? AND source_id=?) OR m.id=(SELECT a.member_id FROM"
                + " golden_redirects g JOIN aliases a ON a.tenant=g.tenant AND"
                + " a.source_id=g.source_anchor WHERE g.tenant=? AND g.old_id=?))",
            (r, n) -> object(r.getString(1)),
            tenant,
            id,
            tenant,
            id,
            tenant,
            id);
    if (rows.isEmpty()) throw new Problem(404, "not_found");
    return rows.getFirst();
  }

  int rebuild(String tenant) {
    var events =
        jdbc.query(
            "SELECT kind,payload FROM source_events WHERE tenant=?",
            (r, n) -> new Merge.Event(r.getString(1), object(r.getString(2))),
            tenant);
    var outcomes = jdbc.queryForList("SELECT * FROM outcomes WHERE tenant=?", tenant);
    Map<String, String> previous = new HashMap<>();
    jdbc.queryForList("SELECT source_id,member_id FROM aliases WHERE tenant=?", tenant)
        .forEach(r -> previous.put(str(r, "source_id"), str(r, "member_id")));
    var result = Merge.build(events, outcomes, previous);
    jdbc.update(
        "INSERT INTO golden_redirects(tenant,old_id,source_anchor) SELECT"
            + " tenant,id,data->'source_ids'->>0 FROM members WHERE tenant=? ON CONFLICT DO"
            + " NOTHING",
        tenant);
    jdbc.update("DELETE FROM aliases WHERE tenant=?", tenant);
    jdbc.update("DELETE FROM members WHERE tenant=?", tenant);
    if (!result.members().isEmpty())
      jdbc.batchUpdate(
          "INSERT INTO members VALUES(?,?,?::jsonb)",
          result.members().stream()
              .map(m -> new Object[] {tenant, str(m, "id"), write(m)})
              .toList());
    if (!result.aliases().isEmpty())
      jdbc.batchUpdate(
          "INSERT INTO aliases VALUES(?,?,?)",
          result.aliases().entrySet().stream()
              .map(e -> new Object[] {tenant, e.getKey(), e.getValue()})
              .toList());
    if (!outcomes.isEmpty())
      jdbc.batchUpdate(
          "UPDATE outcomes SET member_id=? WHERE tenant=? AND id=?",
          outcomes.stream()
              .map(
                  o ->
                      new Object[] {
                        result.aliases().get(str(o, "source_anchor")), tenant, str(o, "id")
                      })
              .toList());
    return result.members().size();
  }

  void failure(String tenant, String code) {
    jdbc.update(
        "INSERT INTO ingest_status(tenant,last_failure,error_code) VALUES(?,now(),?) ON"
            + " CONFLICT(tenant) DO UPDATE SET last_failure=now(),error_code=EXCLUDED.error_code",
        tenant,
        code);
  }

  Map<String, Object> ingest(String tenant, Validation.Batch b) {
    try {
      return tx.execute(
          status -> {
            lock(tenant);
            Map<String, String> eventIds = new HashMap<>();
            for (var row : b.rows())
              if (row.get("_event_id") != null) {
                String id = str(row, "_event_id"), fingerprint = hash(row);
                String previous = eventIds.putIfAbsent(id, fingerprint);
                if (previous != null && !previous.equals(fingerprint))
                  throw new Problem(409, "event_id_conflict");
                var old =
                    jdbc.query(
                        "SELECT payload FROM source_events WHERE tenant=? AND feed=? AND"
                            + " payload->>'_event_id'=?",
                        (r, n1) -> object(r.getString(1)),
                        tenant,
                        b.feed(),
                        id);
                if (!old.isEmpty() && !hash(old.getFirst()).equals(fingerprint))
                  throw new Problem(409, "event_id_conflict");
              }
            var evidence =
                b.rows().stream()
                    .map(
                        row ->
                            Map.of(
                                "hash",
                                hash(Map.of("kind", b.kind(), "payload", row)),
                                "kind",
                                b.kind(),
                                "payload",
                                row))
                    .toList();
            int inserted =
                jdbc.update(
                    "INSERT INTO source_events(tenant,feed,hash,kind,payload) SELECT"
                        + " ?,?,e->>'hash',e->>'kind',e->'payload' FROM"
                        + " jsonb_array_elements(?::jsonb) e ON CONFLICT DO NOTHING",
                    tenant,
                    b.feed(),
                    write(evidence));
            int n =
                jdbc.queryForObject(
                    "SELECT count(*) FROM source_events WHERE tenant=?", Integer.class, tenant);
            if (n > (tenant.startsWith("demo-") ? 200 : 2000))
              throw new Problem(409, "tenant_capacity_exceeded");
            int count =
                inserted > 0
                    ? rebuild(tenant)
                    : jdbc.queryForObject(
                        "SELECT count(*) FROM members WHERE tenant=?", Integer.class, tenant);
            jdbc.update(
                "INSERT INTO ingest_status(tenant,last_success,snapshot_date) VALUES(?,now(),?) ON"
                    + " CONFLICT(tenant) DO UPDATE SET"
                    + " last_success=now(),snapshot_date=GREATEST(ingest_status.snapshot_date,EXCLUDED.snapshot_date),error_code=NULL",
                tenant,
                b.snapshot());
            return Map.of("inserted_events", inserted, "members", count);
          });
    } catch (RuntimeException e) {
      failure(tenant, e instanceof Problem p ? p.code : "ingest_failed");
      throw e;
    }
  }
}
