package com.codeja.master_acdc.catalog.infrastructure.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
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
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class CatalogSecurityConfiguration {
  @Bean
  SecurityFilterChain catalogSecurity(HttpSecurity http, NimbusJwtDecoder decoder)
      throws Exception {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(CatalogSecurityConfiguration::authorities);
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
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(
            resource ->
                resource.jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)));
    return http.build();
  }

  @Bean
  NimbusJwtDecoder catalogJwtDecoder(
      @Value("${shop.services.ordering}") String ordering,
      @Value("${shop.jwt.issuer}") String issuer,
      @Value("${shop.jwt.audience}") String audience) {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withJwkSetUri(ordering + "/.well-known/jwks.json").build();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer), audienceValidator(audience)));
    return decoder;
  }

  static OAuth2TokenValidator<Jwt> audienceValidator(String audience) {
    return jwt -> {
      List<String> audiences = jwt.getAudience();
      return audiences != null && audiences.contains(audience)
          ? OAuth2TokenValidatorResult.success()
          : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    };
  }

  private static Collection<GrantedAuthority> authorities(Jwt jwt) {
    var authorities = new ArrayList<GrantedAuthority>();
    var roles = jwt.getClaimAsStringList("roles");
    if (roles == null) {
      return authorities;
    }
    for (String role : roles) {
      if ("CATALOG_MANAGER".equals(role) || "ADMIN".equals(role)) {
        authorities.add(new SimpleGrantedAuthority("product:write"));
      }
    }
    return authorities;
  }
}
