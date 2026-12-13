package com.codeja.master_acdc.gateway;

import static org.springframework.cloud.gateway.server.mvc.common.MvcUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Fallback de las rutas con circuit breaker: el filtro reenvía aquí (forward) con la excepción que
 * cortó la llamada. Responde siempre con ProblemDetail, nunca con un 200 de cuerpo vacío.
 *
 * <p>Es una función de enrutado y no un controlador: solo atiende el forward interno, así que el
 * gateway no expone API propia (y no versiona contrato OpenAPI). Una petición directa del cliente a
 * /fallback/** la rechaza {@link GatewayFallbackSecurity}.
 */
@Configuration
class GatewayFallbackHandler {
  static final String PATH = "/fallback/unavailable";
  private static final Duration TRANSPORT_RETRY_AFTER = Duration.ofSeconds(1);

  private final Duration openState;

  GatewayFallbackHandler(
      @Value("${resilience4j.circuitbreaker.configs.gateway-route.wait-duration-in-open-state:10s}")
          Duration openState) {
    this.openState = openState;
  }

  @Bean
  RouterFunction<ServerResponse> fallbackRoute() {
    return RouterFunctions.route(path(PATH).and(GatewayFallbackHandler::isForward), this::handle);
  }

  private static boolean isForward(ServerRequest request) {
    return request.servletRequest().getDispatcherType() == DispatcherType.FORWARD;
  }

  private ServerResponse handle(ServerRequest request) {
    var fallback = unavailable(request.servletRequest());
    return ServerResponse.status(fallback.status())
        .header("Retry-After", Long.toString(fallback.retryAfterSeconds()))
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(fallback.problem());
  }

  Unavailable unavailable(HttpServletRequest request) {
    if (request.getAttribute(CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR)
        instanceof Throwable failure) {
      if (GatewayFailures.isCircuitOpen(failure)) {
        return unavailable(
            HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", openState, request);
      }
      if (GatewayFailures.isTimeout(failure)) {
        return unavailable(
            HttpStatus.GATEWAY_TIMEOUT, "gateway-timeout", TRANSPORT_RETRY_AFTER, request);
      }
    }
    return unavailable(
        HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", TRANSPORT_RETRY_AFTER, request);
  }

  // Retry-After es un entero de segundos: se redondea hacia arriba y nunca vale 0 (con una espera
  // de 100 ms en test, toSeconds() daría 0 y el cliente reintentaría al instante).
  static long retryAfterSeconds(Duration wait) {
    return Math.max(1, (wait.toMillis() + 999) / 1000);
  }

  private static Unavailable unavailable(
      HttpStatus status, String code, Duration retryAfter, HttpServletRequest request) {
    var problem = ProblemDetail.forStatusAndDetail(status, status.getReasonPhrase());
    problem.setType(URI.create("https://api.master-acdc.dev/problems/" + code));
    problem.setInstance(URI.create(request.getRequestURI()));
    TraceId.add(problem, request);
    return new Unavailable(status, problem, retryAfterSeconds(retryAfter));
  }

  record Unavailable(HttpStatus status, ProblemDetail problem, long retryAfterSeconds) {}
}
