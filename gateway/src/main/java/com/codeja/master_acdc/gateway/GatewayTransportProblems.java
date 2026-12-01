package com.codeja.master_acdc.gateway;

import jakarta.servlet.http.HttpServletRequest;
import java.io.EOFException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
@Order(-1)
class GatewayTransportProblems {
  @ExceptionHandler(NoResourceFoundException.class)
  ProblemDetail notFound(HttpServletRequest request) {
    var problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Not Found");
    problem.setType(URI.create("about:blank"));
    problem.setInstance(URI.create(request.getRequestURI()));
    return problem;
  }

  @ExceptionHandler(ResourceAccessException.class)
  ProblemDetail handleTransport(ResourceAccessException failure, HttpServletRequest request) {
    var cause = failure.getCause();
    while (cause != null) {
      if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
        return problem(HttpStatus.GATEWAY_TIMEOUT, "gateway-timeout", request);
      }
      if (cause instanceof ConnectException
          || cause instanceof UnknownHostException
          || cause instanceof SocketException
          || cause instanceof EOFException) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", request);
      }
      cause = cause.getCause();
    }
    throw failure;
  }

  private static ProblemDetail problem(HttpStatus status, String code, HttpServletRequest request) {
    var problem = ProblemDetail.forStatusAndDetail(status, status.getReasonPhrase());
    problem.setType(URI.create("https://api.master-acdc.dev/problems/" + code));
    problem.setInstance(URI.create(request.getRequestURI()));
    return problem;
  }
}
