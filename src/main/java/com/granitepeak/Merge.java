package com.granitepeak;

import static com.granitepeak.Json.*;

import java.text.Normalizer;
import java.time.*;
import java.util.*;

final class Merge {
  record Event(String kind, Map<String, Object> payload) {}

  record Result(List<Map<String, Object>> members, Map<String, String> aliases) {}

  record Identity(String name, String phone) {
    String strong() {
      return name != null && phone != null ? name + "|" + phone : null;
    }
  }

  static final Map<String, String> CLAIM_MAP =
      Map.of("EED", "EED", "GSD", "GSD", "BCS-E", "BCS-E", "A1C-LAB", "GSD");
  static final Map<String, String> NICK =
      Map.ofEntries(
          Map.entry("betty", "elizabeth"),
          Map.entry("eliza", "elizabeth"),
          Map.entry("tom", "thomas"),
          Map.entry("tommy", "thomas"),
          Map.entry("dick", "richard"),
          Map.entry("rick", "richard"),
          Map.entry("joe", "joseph"),
          Map.entry("joey", "joseph"),
          Map.entry("chuck", "charles"),
          Map.entry("charlie", "charles"),
          Map.entry("kate", "katherine"),
          Map.entry("kathy", "katherine"),
          Map.entry("cathy", "katherine"),
          Map.entry("catherine", "katherine"),
          Map.entry("tony", "anthony"),
          Map.entry("andy", "andrew"),
          Map.entry("becky", "rebecca"),
          Map.entry("chris", "christopher"),
          Map.entry("dot", "dorothy"),
          Map.entry("nan", "nancy"),
          Map.entry("peggy", "margaret"),
          Map.entry("maggie", "margaret"),
          Map.entry("jen", "jennifer"),
          Map.entry("jenny", "jennifer"),
          Map.entry("deb", "deborah"),
          Map.entry("debbie", "deborah"),
          Map.entry("jack", "john"),
          Map.entry("johnny", "john"),
          Map.entry("steve", "steven"),
          Map.entry("ron", "ronald"),
          Map.entry("don", "donald"),
          Map.entry("bob", "robert"),
          Map.entry("bobby", "robert"),
          Map.entry("rob", "robert"),
          Map.entry("liz", "elizabeth"),
          Map.entry("beth", "elizabeth"),
          Map.entry("bill", "william"),
          Map.entry("will", "william"),
          Map.entry("jim", "james"),
          Map.entry("jimmy", "james"),
          Map.entry("mike", "michael"),
          Map.entry("sue", "susan"),
          Map.entry("pat", "patricia"));

  static String norm(Object x) {
    return Normalizer.normalize(x == null ? "" : x.toString(), Normalizer.Form.NFKD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^a-z0-9]", "");
  }

  static Identity identity(Map<String, Object> m) {
    String p = Objects.toString(m.get("phone"), "").replaceAll("\\D", "");
    if (p.length() == 11 && p.startsWith("1")) p = p.substring(1);
    String first = norm(m.get("first_name")), last = norm(m.get("last_name"));
    String name =
        !first.isEmpty() && !last.isEmpty() && m.get("birth_year") != null
            ? NICK.getOrDefault(first, first) + "|" + last + "|" + m.get("birth_year")
            : null;
    return new Identity(name, p.length() == 10 && !p.matches("0+") ? p : null);
  }

  static String find(Map<String, String> parent, String x) {
    parent.putIfAbsent(x, x);
    if (!parent.get(x).equals(x)) parent.put(x, find(parent, parent.get(x)));
    return parent.get(x);
  }

  static long millis(Object x) {
    if (x == null) return 0;
    if (x instanceof java.sql.Timestamp t) return t.toInstant().toEpochMilli();
    if (x instanceof OffsetDateTime t) return t.toInstant().toEpochMilli();
    String s = x.toString();
    return s.length() == 10
        ? LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        : OffsetDateTime.parse(s).toInstant().toEpochMilli();
  }

  static long eventMillis(Map<String, Object> r) {
    return millis(
        r.get("_time") != null
            ? r.get("_time")
            : r.get("last_contact_at") != null ? r.get("last_contact_at") : r.get("snapshot_date"));
  }

  static Comparator<Map<String, Object>> order =
      Comparator.<Map<String, Object>>comparingLong(
              m ->
                  millis(
                      m.get("_time") != null
                          ? m.get("_time")
                          : m.get("last_contact_at") != null
                              ? m.get("last_contact_at")
                              : m.get("snapshot_date")))
          .thenComparingInt(m -> ((Number) m.getOrDefault("_version", 0)).intValue())
          .thenComparing(Json::hash);

  static Result build(List<Event> events, List<Map<String, Object>> local) {
    return build(events, local, Map.of());
  }

  static Result build(
      List<Event> events, List<Map<String, Object>> local, Map<String, String> priorAliases) {
    List<Map<String, Object>> records =
        events.stream().filter(e -> e.kind.equals("members")).map(Event::payload).toList();
    List<Map<String, Object>> claims =
        events.stream().filter(e -> e.kind.equals("claims")).map(Event::payload).toList();
    Map<String, String> parent = new HashMap<>(), keys = new HashMap<>();
    Map<String, Set<String>> sourceKeys = new HashMap<>();
    Map<String, String> priorRoots = new HashMap<>();
    priorAliases.forEach(
        (source, golden) -> {
          String root = priorRoots.putIfAbsent(golden, source);
          find(parent, source);
          if (root != null) {
            String a = find(parent, source), b = find(parent, root);
            if (!a.equals(b)) parent.put(a.compareTo(b) < 0 ? b : a, a.compareTo(b) < 0 ? a : b);
          }
        });
    Set<String> modern = new HashSet<>();
    for (var r : records) if (r.containsKey("_time")) modern.add(str(r, "member_id"));
    Map<String, Map<String, Object>> projected = new HashMap<>();
    records.stream()
        .sorted(order)
        .forEach(
            r -> {
              var m = projected.computeIfAbsent(str(r, "member_id"), k -> new HashMap<>());
              r.forEach(
                  (k, v) -> {
                    if (v != null) m.put(k, v);
                  });
            });
    List<Map<String, Object>> identityRows = new ArrayList<>();
    for (var r : records) if (!modern.contains(str(r, "member_id"))) identityRows.add(r);
    identityRows.addAll(
        projected.entrySet().stream()
            .filter(e -> modern.contains(e.getKey()))
            .map(Map.Entry::getValue)
            .toList());
    for (var r : identityRows) {
      String strong = identity(r).strong();
      if (strong != null)
        sourceKeys.computeIfAbsent(str(r, "member_id"), k -> new HashSet<>()).add(strong);
    }
    for (var r : identityRows) {
      String source = str(r, "member_id");
      find(parent, source);
      String strong = identity(r).strong();
      if (strong != null && sourceKeys.get(source).size() == 1) {
        if (keys.containsKey(strong)) {
          String a = find(parent, source), b = find(parent, keys.get(strong));
          if (!a.equals(b)) parent.put(a.compareTo(b) < 0 ? b : a, a.compareTo(b) < 0 ? a : b);
        } else keys.put(strong, source);
      }
    }
    Map<String, List<Map<String, Object>>> groups = new TreeMap<>();
    for (var r : records)
      groups.computeIfAbsent(find(parent, str(r, "member_id")), k -> new ArrayList<>()).add(r);
    List<Map<String, Object>> members = new ArrayList<>();
    Map<String, String> aliases = new TreeMap<>();
    Map<String, List<Identity>> identities = new HashMap<>();
    for (var group : groups.entrySet()) {
      var rs = group.getValue();
      String id = "g_" + hash(group.getKey()).substring(0, 32);
      List<String> sources = rs.stream().map(r -> str(r, "member_id")).distinct().sorted().toList();
      sources.forEach(s -> aliases.put(s, id));
      Map<String, Object> m = new HashMap<>();
      rs.stream()
          .sorted(order)
          .forEach(
              r ->
                  r.forEach(
                      (k, v) -> {
                        if (v != null) m.put(k, v);
                      }));
      var gapRows =
          rs.stream()
              .filter(r -> r.get("open_gaps") != null)
              .sorted(
                  Comparator.<Map<String, Object>>comparingLong(
                          r ->
                              millis(
                                  r.get("_time") != null ? r.get("_time") : r.get("snapshot_date")))
                      .thenComparing(order))
              .toList();
      var gapRow = gapRows.isEmpty() ? null : gapRows.getLast();
      String snapshot =
          rs.stream().map(r -> str(r, "snapshot_date")).max(String::compareTo).orElseThrow();
      m.put("snapshot_date", snapshot);
      String gapDate = gapRow == null ? snapshot : str(gapRow, "snapshot_date");
      List<String> gaps = gapRow == null ? List.of() : strings(gapRow.get("open_gaps"));
      m.put(
          "open_gaps",
          gaps.stream()
              .filter(
                  g ->
                      claims.stream()
                          .noneMatch(
                              c ->
                                  sources.contains(str(c, "member_id"))
                                      && g.equals(CLAIM_MAP.get(str(c, "code")))
                                      && str(c, "service_date").compareTo(gapDate) >= 0))
              .toList());
      long revoke =
          rs.stream()
              .filter(r -> Boolean.TRUE.equals(r.get("outreach_opt_out")))
              .mapToLong(r -> eventMillis(r))
              .max()
              .orElse(Long.MIN_VALUE);
      long grant =
          rs.stream()
              .filter(
                  r ->
                      Integer.valueOf(2).equals(r.get("_version"))
                          && Boolean.FALSE.equals(r.get("outreach_opt_out")))
              .mapToLong(r -> eventMillis(r))
              .max()
              .orElse(Long.MIN_VALUE);
      m.put(
          "outreach_opt_out",
          revoke != Long.MIN_VALUE
              ? grant <= revoke
              : rs.stream().noneMatch(r -> r.get("outreach_opt_out") instanceof Boolean));
      m.put(
          "enrollment_status",
          rs.stream().anyMatch(r -> "deceased".equals(r.get("enrollment_status")))
              ? "deceased"
              : rs.stream().anyMatch(r -> "pending".equals(r.get("enrollment_status")))
                  ? "pending"
                  : rs.stream().anyMatch(r -> "active".equals(r.get("enrollment_status")))
                      ? "active"
                      : "pending");
      var history =
          local.stream()
              .filter(o -> sources.contains(str(o, "source_anchor")))
              .sorted(
                  Comparator.<Map<String, Object>>comparingLong(o -> millis(o.get("occurred_at")))
                      .thenComparing(o -> str(o, "id")))
              .toList();
      if (!history.isEmpty()) {
        var latest = history.getLast();
        if (millis(latest.get("occurred_at")) >= millis(m.get("last_contact_at"))) {
          m.put(
              "last_contact_at",
              Instant.ofEpochMilli(millis(latest.get("occurred_at"))).toString());
          m.put("last_contact_outcome", latest.get("outcome"));
        }
      }
      m.remove("member_id");
      m.keySet().removeIf(k -> k.startsWith("_"));
      m.put("id", id);
      m.put("source_ids", sources);
      m.put(
          "review_required",
          sources.stream().anyMatch(s -> sourceKeys.getOrDefault(s, Set.of()).size() > 1));
      members.add(m);
      identities.put(
          id,
          identityRows.stream()
              .filter(r -> sources.contains(str(r, "member_id")))
              .map(Merge::identity)
              .toList());
    }
    for (int a = 0; a < members.size(); a++)
      for (int b = a + 1; b < members.size(); b++) {
        var ma = members.get(a);
        var mb = members.get(b);
        if (identities.get(str(ma, "id")).stream()
            .anyMatch(
                x ->
                    identities.get(str(mb, "id")).stream()
                        .anyMatch(
                            y ->
                                (x.name != null && x.name.equals(y.name))
                                    || (x.phone != null && x.phone.equals(y.phone))))) {
          ma.put("review_required", true);
          mb.put("review_required", true);
        }
      }
    members.sort(Comparator.comparing(m -> str(m, "id")));
    return new Result(members, aliases);
  }

  static List<Map<String, Object>> worklist(
      List<Map<String, Object>> members, String manager, Instant now) {
    Map<String, Integer> risks = Map.of("Very High", 4, "High", 3, "Moderate", 2, "Low", 1);
    List<Map<String, Object>> result = new ArrayList<>();
    for (var m : members) {
      if (!manager.equals(m.get("care_manager"))
          || !"active".equals(m.get("enrollment_status"))
          || Boolean.TRUE.equals(m.get("outreach_opt_out"))
          || Boolean.TRUE.equals(m.get("review_required"))
          || strings(m.get("open_gaps")).isEmpty()) continue;
      long days =
          m.get("last_contact_at") == null
              ? 366
              : Math.max(
                  0,
                  Math.min(
                      365,
                      Math.floorDiv(
                          now.toEpochMilli() - millis(m.get("last_contact_at")), 86400000)));
      var row = new HashMap<>(m);
      row.put(
          "priority_score",
          risks.getOrDefault(str(m, "risk_level"), 0) * 10000
              + strings(m.get("open_gaps")).size() * 1000
              + days);
      result.add(row);
    }
    result.sort(
        Comparator.<Map<String, Object>>comparingLong(
                m -> ((Number) m.get("priority_score")).longValue())
            .reversed()
            .thenComparing(m -> str(m, "id")));
    return result;
  }
}
