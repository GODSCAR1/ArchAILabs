package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.CheckoutCommandProcessor;
import com.codeja.master_acdc.ordering.application.HandleCheckoutTimeoutService;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.scheduler.CheckoutTimeoutJob;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Disparo de los vencimientos de checkout: caso de uso transaccional y job de entrada. */
@Configuration
public class CheckoutTimeoutConfiguration {

  @Bean
  HandleCheckoutTimeoutUseCase handleCheckoutTimeoutUseCase(
      CheckoutSagaStore store,
      CheckoutCommandProcessor processor,
      PublishCheckoutEvents checkoutEvents,
      Clock clock,
      PlatformTransactionManager manager) {
    HandleCheckoutTimeoutService service =
        new HandleCheckoutTimeoutService(store, processor, checkoutEvents, clock);
    return new TransactionalHandleCheckoutTimeout(service, transactions(manager));
  }

  @Bean
  CheckoutTimeoutJob checkoutTimeoutJob(HandleCheckoutTimeoutUseCase timeouts) {
    return new CheckoutTimeoutJob(timeouts);
  }

  private static TransactionTemplate transactions(PlatformTransactionManager manager) {
    TransactionTemplate template = new TransactionTemplate(manager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    return template;
  }
}
