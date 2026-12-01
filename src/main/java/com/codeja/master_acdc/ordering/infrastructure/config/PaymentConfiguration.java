package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment.PaymentsAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment.PaymentsClient;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment.PaymentsHttpInterceptor;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;
import tools.jackson.databind.ObjectMapper;

@Configuration
@ImportHttpServices(group = "payments", types = PaymentsClient.class)
public class PaymentConfiguration {
  @Bean
  public PaymentGateway paymentGateway(PaymentsClient client) {
    return new PaymentsAdapter(client);
  }

  @Bean
  RestClientHttpServiceGroupConfigurer paymentsConfigurer(
      @Value("${shop.payments.base-url}") String url,
      @Value("${shop.payments.timeout}") Duration timeout,
      ObjectMapper json) {
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(timeout);
    factory.setReadTimeout(timeout);
    return groups ->
        groups
            .filterByName("payments")
            .forEachClient(
                (group, client) ->
                    client
                        .baseUrl(url)
                        .requestFactory(factory)
                        .requestInterceptor(new PaymentsHttpInterceptor(json)));
  }
}
