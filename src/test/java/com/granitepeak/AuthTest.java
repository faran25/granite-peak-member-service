package com.granitepeak;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AuthTest {
  @Test
  void passwordHashCompatibilityAndRejection() {
    String h = Auth.passwordHash("invented-long-password");
    assertTrue(Auth.verify("invented-long-password", h));
    assertFalse(Auth.verify("wrong", h));
    assertFalse(Auth.verify("wrong", "malformed"));
  }
}
