package com.codeja.master_acdc.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.filter.Bucket4jFilterFunctions.rateLimit;
import static org.springframework.cloud.gateway.server.mvc.filter.CircuitBreakerFilterFunctions.circuitBreaker;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.web.servlet.function.RequestPredicates.POST;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.caffeine.CaffeineProxyManager;
import io.github.bucket4j.distributed.proxy.AsyncProxyManager;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration
class GatewayRoutes {
  // Lab S25 (ADR 0023): las rutas de ordering comparten su circuito. El filtro va DESPUÉS del rate
  // limiter: un 429 se decide antes y nunca llega al circuito.
  private static final String ORDERING_CIRCUIT = "ordering";
  private static final URI FALLBACK = URI.create("forward:/fallback/unavailable");
  // El cupo se repone entero al final de cada minuto (refillIntervally): como mucho hay que esperar
  // un periodo completo, así que Retry-After es el periodo y no 1 s.
  private static final Duration LIMIT_PERIOD = Duration.ofMinutes(1);

  @Bean
  AsyncProxyManager<String> gatewayBuckets() {
    return new CaffeineProxyManager<String>(Caffeine.newBuilder(), Duration.ofMinutes(2)).asAsync();
  }

  @Bean
  RouterFunction<ServerResponse> ordersRoute(
      @Value("${shop.services.ordering}") String ordering,
      @Value("${shop.rate-limit.orders-per-minute}") long capacity) {
    return route("orders")
        .route(path("/api/orders/**"), http())
        .before(uri(ordering))
        .filter(
            normalizeLimit(
                rateLimit(
                    config -> {
                      config.setCapacity(capacity);
                      config.setPeriod(LIMIT_PERIOD);
                      config.setConfigurationBuilder(ignored -> intervalBucket(capacity));
                      config.setKeyResolver(
                          request -> orderKey(request.servletRequest().getUserPrincipal()));
                    })))
        .filter(circuitBreaker(ORDERING_CIRCUIT, FALLBACK))
        .build();
  }

  @Bean
  RouterFunction<ServerResponse> loginRoute(
      @Value("${shop.services.ordering}") String ordering,
      @Value("${shop.rate-limit.login-per-minute}") long capacity) {
    return route("login")
        .route(POST("/api/auth/login"), http())
        .before(uri(ordering))
        .filter(
            normalizeLimit(
                rateLimit(
                    config -> {
                      config.setCapacity(capacity);
                      config.setPeriod(LIMIT_PERIOD);
                      config.setConfigurationBuilder(ignored -> intervalBucket(capacity));
                      config.setKeyResolver(
                          request -> "login:" + request.servletRequest().getRemoteAddr());
                    })))
        .filter(circuitBreaker(ORDERING_CIRCUIT, FALLBACK))
        .build();
  }

  @Bean
  RouterFunction<ServerResponse> authRoute(@Value("${shop.services.ordering}") String ordering) {
    return route("auth")
        .route(path("/api/auth/**").and(POST("/api/auth/login").negate()), http())
        .before(uri(ordering))
        .filter(circuitBreaker(ORDERING_CIRCUIT, FALLBACK))
        .build();
  }

  static BucketConfiguration intervalBucket(long capacity) {
    return BucketConfiguration.builder()
        .addLimit(
            Bandwidth.builder().capacity(capacity).refillIntervally(capacity, LIMIT_PERIOD).build())
        .build();
  }

  static String orderKey(java.security.Principal principal) {
    return principal instanceof JwtAuthenticationToken jwt
        ? "orders:" + jwt.getToken().getSubject()
        : null;
  }

  private static HandlerFilterFunction<ServerResponse, ServerResponse> normalizeLimit(
      HandlerFilterFunction<ServerResponse, ServerResponse> limiter) {
    return (request, next) -> {
      boolean[] forwarded = {false};
      var result =
          limiter.filter(
              request,
              proxied -> {
                forwarded[0] = true;
                return next.handle(proxied);
              });
      if (forwarded[0] || result.statusCode().value() != 429) {
        return result;
      }
      var problem =
          ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
      problem.setType(URI.create("https://api.master-acdc.dev/problems/too-many-requests"));
      problem.setInstance(URI.create(request.path()));
      TraceId.add(problem, request.servletRequest());
      return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
          .header("Retry-After", Long.toString(LIMIT_PERIOD.toSeconds()))
          .contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .body(problem);
    };
  }
}
