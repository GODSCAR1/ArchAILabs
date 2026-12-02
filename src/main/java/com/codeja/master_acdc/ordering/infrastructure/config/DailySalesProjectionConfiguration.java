package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionControl;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionProcessor;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.DailySalesProjectionRunner;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionProcessorAdapter;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
public class DailySalesProjectionConfiguration {
  @Bean
  OrderProjectionProcessor dailySalesProjectionProcessor(
      JdbcTemplate jdbc,
      ProjectDailySales projector,
      Clock clock,
      @Value("${shop.projections.daily-sales.name:daily-sales}") String name,
      @Value("${shop.projections.batch-size:100}") int batchSize) {
    return new OrderProjectionProcessorAdapter(jdbc, projector::project, clock, name, batchSize);
  }

  @Bean
  OrderProjectionBatch dailySalesProjectionBatch(
      @Qualifier("dailySalesProjectionProcessor") OrderProjectionProcessor processor,
      PlatformTransactionManager manager,
      OrderProjectionControl control) {
    return new TransactionalOrderProjectionBatch(
        processor, new TransactionTemplate(manager), control);
  }

  @Bean
  DailySalesProjectionRunner dailySalesProjectionRunner(
      @Qualifier("dailySalesProjectionBatch") OrderProjectionBatch batch) {
    return new DailySalesProjectionRunner(batch);
  }
}
