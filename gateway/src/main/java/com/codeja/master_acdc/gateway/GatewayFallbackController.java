package com.codeja.master_acdc.gateway;

import static org.springframework.cloud.gateway.server.mvc.common.MvcUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fallback de las rutas con circuit breaker: el filtro reenvía aquí (forward) con la excepción que
 * cortó la llamada. Responde siempre con ProblemDetail, nunca con un 200 de cuerpo vacío.
 */
@RestController
class GatewayFallbackController {
  private static final Duration TRANSPORT_RETRY_AFTER = Duration.ofSeconds(1);

  private final Duration openState;

  GatewayFallbackController(
      @Value("${resilience4j.circuitbreaker.configs.gateway-route.wait-duration-in-open-state:10s}")
          Duration openState) {
    this.openState = openState;
  }

  @GetMapping("/fallback/unavailable")
  ResponseEntity<ProblemDetail> onGet(HttpServletRequest request) {
    return unavailable(request);
  }

  @PostMapping("/fallback/unavailable")
  ResponseEntity<ProblemDetail> onPost(HttpServletRequest request) {
    return unavailable(request);
  }

  @PutMapping("/fallback/unavailable")
  ResponseEntity<ProblemDetail> onPut(HttpServletRequest request) {
    return unavailable(request);
  }

  @PatchMapping("/fallback/unavailable")
  ResponseEntity<ProblemDetail> onPatch(HttpServletRequest request) {
    return unavailable(request);
  }

  @DeleteMapping("/fallback/unavailable")
  ResponseEntity<ProblemDetail> onDelete(HttpServletRequest request) {
    return unavailable(request);
  }

  ResponseEntity<ProblemDetail> unavailable(HttpServletRequest request) {
    if (request.getAttribute(CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR)
        instanceof Throwable failure) {
      if (GatewayFailures.isCircuitOpen(failure)) {
        return response(HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", openState, request);
      }
      if (GatewayFailures.isTimeout(failure)) {
        return response(
            HttpStatus.GATEWAY_TIMEOUT, "gateway-timeout", TRANSPORT_RETRY_AFTER, request);
      }
    }
    return response(
        HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", TRANSPORT_RETRY_AFTER, request);
  }

  // Retry-After es un entero de segundos: se redondea hacia arriba y nunca vale 0 (con una espera
  // de
  // 100 ms en test, toSeconds() daría 0 y el cliente reintentaría al instante).
  static long retryAfterSeconds(Duration wait) {
    return Math.max(1, (wait.toMillis() + 999) / 1000);
  }

  private static ResponseEntity<ProblemDetail> response(
      HttpStatus status, String code, Duration retryAfter, HttpServletRequest request) {
    var problem = ProblemDetail.forStatusAndDetail(status, status.getReasonPhrase());
    problem.setType(URI.create("https://api.master-acdc.dev/problems/" + code));
    problem.setInstance(URI.create(request.getRequestURI()));
    return ResponseEntity.status(status)
        .header("Retry-After", Long.toString(retryAfterSeconds(retryAfter)))
        .body(problem);
  }
}
