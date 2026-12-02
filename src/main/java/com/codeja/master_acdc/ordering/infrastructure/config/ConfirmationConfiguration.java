package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.ConfirmOrderService;
import com.codeja.master_acdc.ordering.application.port.ConfirmOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedConfirmOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.OrderActorResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
public class ConfirmationConfiguration {
  @Bean
  public ConfirmOrderService confirmOrderService(
      OrderRepository orders,
      OrderPayments payments,
      OrderAmountCalculator amounts,
      PaymentGateway gateway,
      OrderPaymentPhasesUseCase phases) {
    return new ConfirmOrderService(orders, payments, amounts, gateway, phases);
  }

  @Bean
  @Primary
  public ConfirmOrderUseCase confirmOrderUseCase(
      ConfirmOrderService service, OrderActorResolver actor) {
    return new AuthorizedConfirmOrderUseCase(service, actor);
  }
}
