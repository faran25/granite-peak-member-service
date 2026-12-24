package com.granitepeak;

import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
class Errors {
  @ExceptionHandler(Exception.class)
  void handle(Exception e, HttpServletRequest req, HttpServletResponse res) throws IOException {
    int status =
        e instanceof Problem p
            ? p.status
            : e instanceof HttpMessageNotReadableException
                ? 400
                : e instanceof NoResourceFoundException
                    ? 404
                    : e instanceof HttpRequestMethodNotSupportedException ? 405 : 500;
    String code =
        e instanceof Problem p
            ? p.code
            : status == 404 ? "not_found" : status < 500 ? "invalid_request" : "internal_error";
    PrivacyFilter.error(req, res, status, code);
  }
}
