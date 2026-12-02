package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.InvalidOrderMinVersionException;
import com.codeja.master_acdc.ordering.application.OrderProjectionPendingException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogCallFailedException;
import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InsufficientStockException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidLineException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderSortException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderStatusException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidQuantityException;
import com.codeja.master_acdc.ordering.domain.exception.MissingOrderStatusException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRefundableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentDeclinedException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.exception.UnknownProductException;
import java.net.URI;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Traduce los errores de creación de pedido a {@code ProblemDetail} con un type propio. */
@RestControllerAdvice(
    assignableTypes = {
      OrderCommandController.class,
      OrderQueryController.class,
      OrderConfirmationController.class,
      OrderRefundController.class
    })
class OrderExceptionHandler {

  private static final String TYPE_BASE = "https://api.master-acdc.dev/problems/";

  @ExceptionHandler(InvalidOrderMinVersionException.class)
  ProblemDetail handleInvalidOrderMinVersion(InvalidOrderMinVersionException exception) {
    return problem(HttpStatus.BAD_REQUEST, "invalid-order-min-version", exception.getMessage());
  }

  @ExceptionHandler(OrderProjectionPendingException.class)
  ResponseEntity<ProblemDetail> handleOrderProjectionPending(
      OrderProjectionPendingException exception) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(
            problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "order-projection-pending",
                exception.getMessage()));
  }

  @ExceptionHandler(CatalogCallFailedException.class)
  ProblemDetail handleCatalogCallFailed(CatalogCallFailedException exception) {
    return problem(HttpStatus.INTERNAL_SERVER_ERROR, "catalog-call-failed", exception.getMessage());
  }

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
    return problem;
  }

  @ExceptionHandler(CatalogUnavailableException.class)
  ResponseEntity<ProblemDetail> handleCatalogUnavailable(CatalogUnavailableException exception) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(
            problem(HttpStatus.SERVICE_UNAVAILABLE, "catalog-unavailable", exception.getMessage()));
  }

  @ExceptionHandler(OrderNotConfirmableException.class)
  ProblemDetail handleOrderNotConfirmable(OrderNotConfirmableException exception) {
    return problem(HttpStatus.CONFLICT, "order-not-confirmable", exception.getMessage());
  }

  @ExceptionHandler(PaymentDeclinedException.class)
  ProblemDetail handlePaymentDeclined(PaymentDeclinedException exception) {
    return problem(HttpStatus.PAYMENT_REQUIRED, "payment-declined", exception.getMessage());
  }

  @ExceptionHandler(PaymentPriceUnavailableException.class)
  ProblemDetail handlePaymentPriceUnavailable(PaymentPriceUnavailableException exception) {
    return problem(
        HttpStatus.UNPROCESSABLE_ENTITY, "payment-price-unavailable", exception.getMessage());
  }

  @ExceptionHandler(PaymentTimeoutException.class)
  ProblemDetail handlePaymentTimeout(PaymentTimeoutException exception) {
    return problem(HttpStatus.GATEWAY_TIMEOUT, "payment-timeout", exception.getMessage());
  }

  @ExceptionHandler(PaymentUnavailableException.class)
  ProblemDetail handlePaymentUnavailable(PaymentUnavailableException exception) {
    return problem(HttpStatus.BAD_GATEWAY, "payment-unavailable", exception.getMessage());
  }

  @ExceptionHandler(InvalidOrderSortException.class)
  ProblemDetail handleInvalidOrderSort(InvalidOrderSortException exception) {
    return problem(HttpStatus.BAD_REQUEST, "invalid-order-sort", exception.getMessage());
  }

  @ExceptionHandler(MissingOrderStatusException.class)
  ProblemDetail handleMissingOrderStatus(MissingOrderStatusException exception) {
    return problem(HttpStatus.BAD_REQUEST, "missing-order-status", exception.getMessage());
  }

  @ExceptionHandler(InvalidOrderStatusException.class)
  ProblemDetail handleInvalidOrderStatus(InvalidOrderStatusException exception) {
    return problem(HttpStatus.BAD_REQUEST, "invalid-order-status", exception.getMessage());
  }

  @ExceptionHandler(EmptyOrderException.class)
  ProblemDetail handleEmptyOrder(EmptyOrderException exception) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "empty-order", exception.getMessage());
  }

  @ExceptionHandler(InvalidLineException.class)
  ProblemDetail handleInvalidLine(InvalidLineException exception) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid-line", exception.getMessage());
  }

  @ExceptionHandler(InvalidQuantityException.class)
  ProblemDetail handleInvalidQuantity(InvalidQuantityException exception) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid-quantity", exception.getMessage());
  }

  @ExceptionHandler(DuplicateProductException.class)
  ProblemDetail handleDuplicateProduct(DuplicateProductException exception) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "duplicate-product", exception.getMessage());
  }

  @ExceptionHandler(UnknownProductException.class)
  ProblemDetail handleUnknownProduct(UnknownProductException exception) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "unknown-product", exception.getMessage());
  }

  @ExceptionHandler(InsufficientStockException.class)
  ProblemDetail handleInsufficientStock(InsufficientStockException exception) {
    return problem(HttpStatus.CONFLICT, "insufficient-stock", exception.getMessage());
  }

  @ExceptionHandler(OrderNotFoundException.class)
  ProblemDetail handleOrderNotFound(OrderNotFoundException exception) {
    return problem(HttpStatus.NOT_FOUND, "order-not-found", exception.getMessage());
  }

  @ExceptionHandler(OrderNotCancellableException.class)
  ProblemDetail handleOrderNotCancellable(OrderNotCancellableException exception) {
    return problem(HttpStatus.CONFLICT, "order-not-cancellable", exception.getMessage());
  }

  private static ProblemDetail problem(HttpStatus status, String slug, String detail) {
    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, detail);
    problemDetail.setType(URI.create(TYPE_BASE + slug));
    return problemDetail;
  }

  @ExceptionHandler(OrderNotRefundableException.class)
  ProblemDetail handleOrderNotRefundable(OrderNotRefundableException exception) {
    return problem(HttpStatus.CONFLICT, "order-not-refundable", exception.getMessage());
  }
}
