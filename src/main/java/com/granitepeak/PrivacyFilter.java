package com.granitepeak;

import static com.granitepeak.Json.*;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class PrivacyFilter extends OncePerRequestFilter {
  final Auth auth;
  static final Set<String> ROUTES =
      Set.of(
          "/",
          "/health",
          "/ready",
          "/admin",
          "/v1/session",
          "/v1/logout",
          "/v1/ingest",
          "/v1/reprocess",
          "/v1/members/lookup",
          "/v1/members/search",
          "/v1/worklist",
          "/v1/outcomes",
          "/v1/outcomes/history",
          "/v1/status");

  PrivacyFilter(Auth auth) {
    this.auth = auth;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    String id = UUID.randomUUID().toString();
    req.setAttribute("request_id", id);
    long start = System.nanoTime();
    res.setHeader("X-Request-ID", id);
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader(
        "Content-Security-Policy",
        "default-src 'none'; style-src 'unsafe-inline'; form-action 'none'; frame-ancestors"
            + " 'none'");
    try {
      if (!ROUTES.contains(req.getRequestURI())) throw new Problem(404, "not_found");
      if (!(req.getRequestURI().startsWith("/v1/") ? "POST" : "GET").equals(req.getMethod()))
        throw new Problem(405, "invalid_request");
      if (req.getContentLengthLong() > 524288) throw new Problem(413, "invalid_request");
      if (req.getRequestURI().startsWith("/v1/") && !req.getRequestURI().equals("/v1/session"))
        req.setAttribute("actor", auth.authenticate(req.getHeader("Authorization")));
      HttpServletRequest forwarded = req;
      if ("POST".equals(req.getMethod())) {
        byte[] body = req.getInputStream().readNBytes(524289);
        if (body.length > 524288) throw new Problem(413, "invalid_request");
        forwarded =
            new HttpServletRequestWrapper(req) {
              @Override
              public ServletInputStream getInputStream() {
                ByteArrayInputStream in = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                  public int read() {
                    return in.read();
                  }

                  public boolean isFinished() {
                    return in.available() == 0;
                  }

                  public boolean isReady() {
                    return true;
                  }

                  public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                  }
                };
              }

              @Override
              public BufferedReader getReader() {
                return new BufferedReader(
                    new InputStreamReader(
                        getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
              }
            };
      }
      chain.doFilter(forwarded, res);
    } catch (Problem e) {
      error(req, res, e.status, e.code);
    } catch (Exception e) {
      error(req, res, 500, "internal_error");
    } finally {
      System.out.println(
          write(
              Map.of(
                  "event",
                  "request",
                  "request_id",
                  id,
                  "route",
                  ROUTES.contains(req.getRequestURI()) ? req.getRequestURI() : "unmatched",
                  "method",
                  Set.of("GET", "POST").contains(req.getMethod()) ? req.getMethod() : "other",
                  "status",
                  res.getStatus(),
                  "duration_ms",
                  (System.nanoTime() - start) / 1000000)));
    }
  }

  static void error(HttpServletRequest req, HttpServletResponse res, int status, String code)
      throws IOException {
    res.setStatus(status);
    res.setContentType("application/json");
    res.getWriter()
        .write(
            write(
                Map.of(
                    "error",
                    code,
                    "request_id",
                    Objects.toString(req.getAttribute("request_id"), "unavailable"))));
  }
}
