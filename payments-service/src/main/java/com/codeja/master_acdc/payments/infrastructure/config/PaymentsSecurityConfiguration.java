package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.infrastructure.adapters.in.web.PaymentSecurityProblems;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class PaymentsSecurityConfiguration {
  @Bean
  PaymentSecurityProblems paymentSecurityProblems(ObjectMapper json) {
    return new PaymentSecurityProblems(json);
  }

  @Bean
  SecurityFilterChain paymentsSecurity(
      HttpSecurity http, JwtDecoder decoder, PaymentSecurityProblems problems, Environment env)
      throws Exception {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(
        jwt -> {
          List<String> roles = jwt.getClaimAsStringList("roles");
          return roles != null && roles.contains("CUSTOMER")
              ? List.of(new SimpleGrantedAuthority("order:confirm-own"))
              : List.of();
        });
    var entryPoint = problems.entryPoint(new BearerTokenAuthenticationEntryPoint());
    var denied = problems.deniedHandler();
    http.csrf(
            csrf ->
                csrf.ignoringRequestMatchers(
                    PathPatternRequestMatcher.withDefaults()
                        .matcher(HttpMethod.POST, "/api/payments/authorizations")))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.GET, "/actuator/health")
                    .permitAll()
                    .requestMatchers(prometheusOnManagementPort(env))
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            errors -> errors.authenticationEntryPoint(entryPoint).accessDeniedHandler(denied))
        .oauth2ResourceServer(
            resource ->
                resource
                    .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter))
                    .authenticationEntryPoint(entryPoint)
                    .accessDeniedHandler(denied));
    return http.build();
  }

  @Bean
  JwtDecoder paymentsJwtDecoder(
      @Value("${shop.services.ordering}") String ordering,
      @Value("${shop.jwt.issuer}") String issuer,
      @Value("${shop.jwt.audience}") String audience) {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withJwkSetUri(ordering + "/.well-known/jwks.json").build();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer),
            jwt -> {
              List<String> audiences = jwt.getAudience();
              return audiences != null && audiences.contains(audience)
                  ? OAuth2TokenValidatorResult.success()
                  : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
            }));
    return token -> {
      try {
        return decoder.decode(token);
      } catch (JwtException failure) {
        throw new BadJwtException("Invalid or unverifiable token", failure);
      }
    };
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
