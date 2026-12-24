package com.granitepeak;

import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.*;

@RestController
class Admin {
  @GetMapping(value = "/admin", produces = "text/html")
  String page(HttpServletResponse response) throws java.io.IOException {
    String nonce = java.util.UUID.randomUUID().toString();
    response.setHeader(
        "Content-Security-Policy",
        "default-src 'none'; script-src 'nonce-"
            + nonce
            + "'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none';"
            + " frame-ancestors 'none'");
    return new ClassPathResource("admin.html")
        .getContentAsString(StandardCharsets.UTF_8)
        .replace("NONCE", nonce);
  }
}
