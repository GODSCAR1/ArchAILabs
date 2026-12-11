package com.codeja.master_acdc.gateway;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;

/**
 * El fallback también responde a las rutas públicas (GET /api/products/**). El forward se filtra
 * como una petición más (Boot 4 registra la cadena de seguridad para todos los dispatcher types),
 * así que necesita su propia cadena: solo se permite el forward interno (sin datos de negocio, una
 * constante 503/504) y cualquier petición directa del cliente a /fallback/** se rechaza con 403.
 * CSRF sigue activo para las peticiones externas y se exime únicamente el forward interno.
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
        .authorizeHttpRequests(
            requests ->
                requests
                    .dispatcherTypeMatchers(DispatcherType.FORWARD)
                    .permitAll()
                    .anyRequest()
                    .denyAll())
        // 403 y no 401: ninguna credencial da acceso a una llamada directa al fallback. Se fija el
        // estado sin sendError: sendError despacha a /error, que protege la cadena principal y
        // convertiría el 403 en un 401 para el anónimo.
        .exceptionHandling(
            errors ->
                errors
                    .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.FORBIDDEN))
                    .accessDeniedHandler(
                        (request, response, denied) ->
                            response.setStatus(HttpStatus.FORBIDDEN.value())));
    return http.build();
  }
}
