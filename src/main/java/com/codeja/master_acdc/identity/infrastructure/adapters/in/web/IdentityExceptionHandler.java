package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import com.codeja.master_acdc.TraceId;
import com.codeja.master_acdc.identity.domain.model.IdentityException;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(
    assignableTypes = {
      AuthController.class,
      LoginController.class,
      SessionController.class,
      PasswordResetController.class,
      AdminUsersController.class,
      AdminUserManagementController.class
    })
public class IdentityExceptionHandler {
  @ExceptionHandler(MethodArgumentNotValidException.class)
  ProblemDetail handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
    String detail =
        exception.getBindingResult().getFieldErrors().stream()
            .map(error -> error.getField() + " " + error.getDefaultMessage())
            .collect(Collectors.joining("; "));
    return invalidRequest(detail);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail handleHttpMessageNotReadable(HttpMessageNotReadableException exception) {
    return invalidRequest("request body is missing or malformed");
  }

  private static ProblemDetail invalidRequest(String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    problem.setTitle("Invalid request");
    TraceId.add(problem);
    return problem;
  }

  @ExceptionHandler(IdentityException.class)
  public ProblemDetail handle(IdentityException exception, HttpServletResponse response) {
    int status =
        switch (exception.code()) {
          case "email-already-registered" -> 409;
          case "user-not-found" -> 404;
          case "invalid-credentials", "invalid-refresh-token" -> 401;
          case "authentication-busy", "session-version-unavailable" -> 503;
          default -> 400;
        };
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            org.springframework.http.HttpStatusCode.valueOf(status), exception.code());
    problem.setType(URI.create("https://api.master-acdc.dev/problems/" + exception.code()));
    if (status == 503) {
      response.setHeader("Retry-After", "1");
    }
    TraceId.add(problem);
    return problem;
  }
}
