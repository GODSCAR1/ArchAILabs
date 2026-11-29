package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import feign.Request;
import feign.RequestInterceptor;
import feign.Retryer;
import feign.codec.ErrorDecoder;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.ObjectMapper;

class PaymentsFeignConfiguration {
  @Bean
  Request.Options paymentsOptions(@Value("${shop.payments.timeout}") String configuredTimeout) {
    Duration timeout = Duration.parse(configuredTimeout);
    return new Request.Options(
        timeout.toMillis(), TimeUnit.MILLISECONDS, timeout.toMillis(), TimeUnit.MILLISECONDS, true);
  }

  @Bean
  Retryer paymentsRetryer() {
    return Retryer.NEVER_RETRY;
  }

  @Bean
  RequestInterceptor paymentsBearerInterceptor() {
    return template -> {
      var authentication = SecurityContextHolder.getContext().getAuthentication();
      if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
        throw new IllegalStateException("Authenticated user JWT is required");
      }
      template.header("Authorization", "Bearer " + jwt.getToken().getTokenValue());
    };
  }

  @Bean
  ErrorDecoder paymentsErrorDecoder(ObjectMapper json) {
    return new PaymentsErrorDecoder(json);
  }
}
