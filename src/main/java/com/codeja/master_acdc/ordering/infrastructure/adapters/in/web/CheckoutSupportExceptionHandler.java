package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.TraceId;
import com.codeja.master_acdc.ordering.application.OrderProjectionPendingException;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCompensationNotStuckException;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutConflictException;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Advice propio de los controladores de soporte: traduce solo excepciones concretas. */
@RestControllerAdvice(
    assignableTypes = {OrderSupportController.class, CheckoutCompensationController.class})
class CheckoutSupportExceptionHandler {
  private static final String TYPE_BASE = "https://api.master-acdc.dev/problems/";

  @ExceptionHandler(OrderNotFoundException.class)
  ProblemDetail handleOrderNotFound(OrderNotFoundException exception) {
    return problem(HttpStatus.NOT_FOUND, "order-not-found", exception.getMessage());
  }

  @ExceptionHandler(OrderProjectionPendingException.class)
  ResponseEntity<ProblemDetail> handlePending(OrderProjectionPendingException exception) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(
            problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "order-projection-pending",
                exception.getMessage()));
  }

  @ExceptionHandler(CheckoutCompensationNotStuckException.class)
  ProblemDetail handleNotStuck(CheckoutCompensationNotStuckException exception) {
    return problem(HttpStatus.CONFLICT, "checkout-compensation-not-stuck", exception.getMessage());
  }

  @ExceptionHandler(CheckoutConflictException.class)
  ProblemDetail handleConflict(CheckoutConflictException exception) {
    return problem(HttpStatus.CONFLICT, "checkout-conflict", exception.getMessage());
  }

  @ExceptionHandler(CheckoutUnavailableException.class)
  ResponseEntity<ProblemDetail> handleUnavailable(CheckoutUnavailableException exception) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(
            problem(
                HttpStatus.SERVICE_UNAVAILABLE, "checkout-unavailable", exception.getMessage()));
  }

  private static ProblemDetail problem(HttpStatus status, String slug, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(URI.create(TYPE_BASE + slug));
    TraceId.add(problem);
    return problem;
  }
}
