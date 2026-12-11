package com.codeja.master_acdc.gateway;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;

/**
 * El fallback también responde a las rutas públicas (GET /api/products/**). El forward se filtra
 * como una petición más (Boot 4 registra la cadena de seguridad para todos los dispatcher types),
 * así que necesita su propia cadena. Solo expone una constante 503, sin datos de negocio; CSRF
 * sigue activo para las peticiones externas y se exime únicamente el forward interno.
 */
@Configuration
class GatewayFallbackSecurity {
  @Bean
  @Order(0)
  SecurityFilterChain fallbackSecurityFilterChain(HttpSecurity http) throws Exception {
    http.securityMatcher("/fallback/**")
        .csrf(
            csrf ->
                csrf.ignoringRequestMatchers(
                    new DispatcherTypeRequestMatcher(DispatcherType.FORWARD)))
        .authorizeHttpRequests(requests -> requests.anyRequest().permitAll());
    return http.build();
  }
}
