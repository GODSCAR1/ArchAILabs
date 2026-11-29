package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.events.ScheduledConfirmationRelay;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderConfirmationRelay;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
public class ConfirmationRelayConfiguration {
  @Bean
  public OrderConfirmationRelay orderConfirmationRelay(
      JdbcTemplate jdbc, StockProjection projection, PlatformTransactionManager manager) {
    return new OrderConfirmationRelay(jdbc, projection, new TransactionTemplate(manager));
  }

  @Bean
  public ScheduledConfirmationRelay scheduledConfirmationRelay(OrderConfirmationRelay relay) {
    return new ScheduledConfirmationRelay(relay::processOne);
  }
}
