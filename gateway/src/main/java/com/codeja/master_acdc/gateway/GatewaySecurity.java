package com.codeja.master_acdc.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.ObjectMapper;

@Configuration
class GatewaySecurity {
  @Bean
  SecurityFilterChain gatewaySecurityFilterChain(
      HttpSecurity http, ObjectMapper json, Environment env) {
    var entryPoint = new UnauthorizedEntryPoint(json);
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            requests ->
                requests
                    .requestMatchers(HttpMethod.GET, "/actuator/health")
                    .permitAll()
                    .requestMatchers(prometheusOnManagementPort(env))
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/products/**")
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/auth/register",
                        "/api/auth/login",
                        "/api/auth/refresh",
                        "/api/auth/logout",
                        "/api/auth/password-reset/request",
                        "/api/auth/password-reset/confirm")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(errors -> errors.authenticationEntryPoint(entryPoint))
        .oauth2ResourceServer(
            oauth -> oauth.authenticationEntryPoint(entryPoint).jwt(Customizer.withDefaults()));
    return http.build();
  }

  @Bean
  JwtDecoder gatewayJwtDecoder(
      @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwks,
      @Value("${shop.jwt.issuer}") String issuer,
      @Value("${shop.jwt.audience}") String audience) {
    var decoder =
        NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256).build();
    OAuth2TokenValidator<Jwt> audienceValidator =
        jwt -> {
          var audiences = jwt.getAudience();
          return audiences != null && audiences.contains(audience)
              ? OAuth2TokenValidatorResult.success()
              : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        };
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer), audienceValidator));
    return decoder;
  }

  static final class UnauthorizedEntryPoint
      implements org.springframework.security.web.AuthenticationEntryPoint {
    private final ObjectMapper json;

    UnauthorizedEntryPoint(ObjectMapper json) {
      this.json = json;
    }

    @Override
    public void commence(
        jakarta.servlet.http.HttpServletRequest request,
        jakarta.servlet.http.HttpServletResponse response,
        org.springframework.security.core.AuthenticationException exception)
        throws java.io.IOException {
      response.setStatus(401);
      response.setHeader("WWW-Authenticate", "Bearer");
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      var problem =
          ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Authentication required");
      problem.setType(java.net.URI.create("https://api.master-acdc.dev/problems/unauthorized"));
      problem.setInstance(java.net.URI.create(request.getRequestURI()));
      // Lab S26: TraceIdFilter corre antes que Spring Security, así que el 401 ya tiene traza.
      TraceId.add(problem, request);
      json.writeValue(response.getOutputStream(), problem);
    }
  }

  /**
   * Lab S26: {@code GET /actuator/prometheus} sin credenciales solo si la petición entra por el
   * puerto de gestión ({@code local.management.port}). El compose no lo publica: solo Prometheus
   * llega a él por la red interna. Por el puerto principal, o sin puerto de gestión propio (tests
   * con MockMvc), no coincide y la petición sigue las reglas de siempre.
   */
  static RequestMatcher prometheusOnManagementPort(Environment env) {
    RequestMatcher path =
        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/actuator/prometheus");
    return request ->
        path.matches(request)
            && String.valueOf(request.getLocalPort())
                .equals(env.getProperty("local.management.port"));
  }
}
