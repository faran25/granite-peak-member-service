package com.granitepeak;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

final class Json {
  static final ObjectMapper MAPPER = new ObjectMapper();

  static Map<String, Object> object(String json) {
    try {
      return MAPPER.readValue(json, new TypeReference<>() {});
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid JSON");
    }
  }

  static String write(Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid JSON");
    }
  }

  static Object sorted(Object x) {
    if (x instanceof Map<?, ?> m) {
      Map<String, Object> t = new TreeMap<>();
      m.forEach((k, v) -> t.put(k.toString(), sorted(v)));
      return t;
    }
    if (x instanceof List<?> l) return l.stream().map(Json::sorted).toList();
    return x;
  }

  static String hash(Object x) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(
                      (x instanceof String s ? s : write(sorted(x)))
                          .getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException("Hash unavailable");
    }
  }

  static String str(Map<String, Object> m, String k) {
    return m.get(k) == null ? null : m.get(k).toString();
  }

  @SuppressWarnings("unchecked")
  static List<String> strings(Object x) {
    return x == null ? List.of() : (List<String>) x;
  }
}
