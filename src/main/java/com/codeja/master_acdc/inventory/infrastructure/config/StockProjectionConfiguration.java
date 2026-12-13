package com.codeja.master_acdc.inventory.infrastructure.config;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockOutboxProjectionAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@EnableScheduling
public class StockProjectionConfiguration {
  @Bean
  @ConditionalOnProperty(
      name = "catalog.stock-sync.enabled",
      havingValue = "true",
      matchIfMissing = true)
  StockReconciliationJob stockReconciliationJob(JdbcTemplate jdbc, StockProjection projection) {
    return new StockReconciliationJob(jdbc, projection);
  }

  @Bean
  StockProjection stockProjection(
      JdbcTemplate jdbc, PlatformTransactionManager manager, TraceContext trace) {
    StockOutboxProjectionAdapter delegate = new StockOutboxProjectionAdapter(jdbc, trace);
    TransactionTemplate transaction = new TransactionTemplate(manager);
    return productIds -> transaction.executeWithoutResult(status -> delegate.publish(productIds));
  }
}
