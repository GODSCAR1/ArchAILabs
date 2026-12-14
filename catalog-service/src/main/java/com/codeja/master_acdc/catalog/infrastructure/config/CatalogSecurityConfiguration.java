package com.codeja.master_acdc.catalog.infrastructure.config;

import com.codeja.master_acdc.catalog.infrastructure.adapters.in.web.CatalogSecurityProblems;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class CatalogSecurityConfiguration {
  @Bean
  CatalogSecurityProblems catalogSecurityProblems(ObjectMapper json) {
    return new CatalogSecurityProblems(json);
  }

  @Bean
  SecurityFilterChain catalogSecurity(
      HttpSecurity http,
      NimbusJwtDecoder decoder,
      CatalogSecurityProblems problems,
      @Value("${shop.jwt.audience}") String userAudience,
      Environment env)
      throws Exception {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(CatalogSecurityConfiguration::authorities);
    var entryPoint = problems.entryPoint(new BearerTokenAuthenticationEntryPoint());
    var denied = problems.deniedHandler();
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        HttpMethod.GET,
                        "/api/products/**",
                        "/api/categories/**",
                        "/actuator/health")
                    .permitAll()
                    .requestMatchers(prometheusOnManagementPort(env))
                    .permitAll()
                    // Lab S24 (ADR 0020): el stock llega por inventory.stock-levels; la antigua
                    // ruta de
                    // escritura se deniega a todos, también al token de servicio.
                    .requestMatchers(HttpMethod.PUT, "/internal/catalog/stock")
                    .denyAll()
                    .anyRequest()
                    .access(
                        (authentication, context) ->
                            new AuthorizationDecision(
                                hasAudience(authentication.get(), userAudience))))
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
  NimbusJwtDecoder catalogJwtDecoder(
      @Value("${shop.services.ordering}") String ordering,
      @Value("${shop.jwt.issuer}") String issuer,
      @Value("${shop.jwt.audience}") String audience,
      @Value("${shop.jwt.service-audience}") String serviceAudience) {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withJwkSetUri(ordering + "/.well-known/jwks.json").build();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer),
            audienceValidator(audience, serviceAudience)));
    return decoder;
  }

  static OAuth2TokenValidator<Jwt> audienceValidator(String... audiencesAllowed) {
    return jwt -> {
      List<String> audiences = jwt.getAudience();
      return audiences != null
              && java.util.Arrays.stream(audiencesAllowed).anyMatch(audiences::contains)
          ? OAuth2TokenValidatorResult.success()
          : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    };
  }

  private static boolean hasAudience(Authentication authentication, String audience) {
    if (authentication instanceof JwtAuthenticationToken jwt) {
      List<String> audiences = jwt.getToken().getAudience();
      return audiences != null && audiences.contains(audience);
    }
    return false;
  }

  private static Collection<GrantedAuthority> authorities(Jwt jwt) {
    var authorities = new ArrayList<GrantedAuthority>();
    var roles = jwt.getClaimAsStringList("roles");
    if (roles == null) {
      return authorities;
    }
    for (String role : roles) {
      if ("SERVICE".equals(role)) {
        authorities.add(new SimpleGrantedAuthority("ROLE_SERVICE"));
      }
      if ("CATALOG_MANAGER".equals(role) || "ADMIN".equals(role)) {
        authorities.add(new SimpleGrantedAuthority("product:write"));
      }
    }
    return authorities;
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
