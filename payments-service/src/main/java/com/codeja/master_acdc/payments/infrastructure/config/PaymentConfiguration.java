package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.AuthorizePaymentService;
import com.codeja.master_acdc.payments.application.port.AuthorizePaymentUseCase;
import com.codeja.master_acdc.payments.domain.port.Authorizations;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.security.AuthorizedPayment;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.AuthorizationPersistenceAdapter;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence.AuthorizationRepository;
import com.codeja.master_acdc.payments.infrastructure.tracing.TraceContext;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class PaymentConfiguration {
  @Bean
  TraceContext paymentsTraceContext(Tracer tracer, ObservationRegistry observations) {
    return new TraceContext(tracer, observations);
  }

  @Bean
  Authorizations authorizations(JdbcTemplate jdbc, AuthorizationRepository repository) {
    return new AuthorizationPersistenceAdapter(jdbc, repository);
  }

  @Bean
  AuthorizePaymentUseCase authorizePaymentUseCase(
      Authorizations authorizations, @Value("${payments.max-amount}") BigDecimal maximum) {
    return new AuthorizedPayment(new AuthorizePaymentService(authorizations, maximum));
  }
}
