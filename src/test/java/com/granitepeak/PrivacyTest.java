package com.granitepeak;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.io.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PrivacyTest {
  @Test
  void preservesPasswordWhitespace() throws Exception {
    Database db = mock(Database.class);
    Auth auth = mock(Auth.class);
    when(auth.login("invented-actor", "  exact-password  "))
        .thenReturn(java.util.Map.of("token", "invented-token"));
    var mvc =
        MockMvcBuilders.standaloneSetup(new Api(db, auth))
            .setControllerAdvice(new Errors())
            .addFilters(new PrivacyFilter(auth))
            .build();
    assertEquals(
        200,
        mvc.perform(
                post("/v1/session")
                    .contentType("application/json")
                    .content("{\"actor\":\"invented-actor\",\"password\":\"  exact-password  \"}"))
            .andReturn()
            .getResponse()
            .getStatus());
    verify(auth).login("invented-actor", "  exact-password  ");
  }

  @Test
  void sanitizesUnexpectedErrorsReadinessAndInvalidPayloads() throws Exception {
    Database db = mock(Database.class);
    Auth auth = mock(Auth.class);
    var mvc =
        MockMvcBuilders.standaloneSetup(new Api(db, auth), new Admin())
            .setControllerAdvice(new Errors())
            .addFilters(new PrivacyFilter(auth))
            .build();
    var output = new ByteArrayOutputStream();
    PrintStream previous = System.out;
    System.setOut(new PrintStream(output));
    try {
      var ready = mvc.perform(get("/ready")).andReturn().getResponse();
      assertEquals(503, ready.getStatus());
      assertFalse(ready.getContentAsString().contains("Exception"));
      var invalid =
          mvc.perform(
                  post("/v1/session")
                      .contentType("application/json")
                      .content("{\"sensitive\":\"NEVER_PRINT_THIS\"}"))
              .andReturn()
              .getResponse();
      assertEquals(400, invalid.getStatus());
      assertFalse(invalid.getContentAsString().contains("NEVER_PRINT_THIS"));
      var admin = mvc.perform(get("/admin")).andReturn().getResponse();
      assertEquals(200, admin.getStatus());
      assertTrue(admin.getHeader("Content-Security-Policy").contains("nonce-"));
      assertFalse(admin.getContentAsString().contains("NONCE"));
      var big =
          mvc.perform(
                  post("/v1/session").contentType("application/json").content("x".repeat(524289)))
              .andReturn()
              .getResponse();
      assertEquals(413, big.getStatus());
      mvc.perform(get("/unmatched/NEVER_PRINT_THIS")).andReturn();
    } finally {
      System.setOut(previous);
    }
    assertFalse(output.toString().contains("NEVER_PRINT_THIS"));
    assertFalse(output.toString().contains("sensitive"));
  }
}
