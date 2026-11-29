package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment.PaymentsAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment.PaymentsFeignClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableFeignClients(clients = PaymentsFeignClient.class)
public class PaymentConfiguration {
  @Bean
  public PaymentGateway paymentGateway(PaymentsFeignClient client) {
    return new PaymentsAdapter(client);
  }
}
