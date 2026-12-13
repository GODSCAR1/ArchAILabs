package com.codeja.master_acdc.inventory.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class StockReconciliationConfigurationTest {
  @Test
  @DisplayName("Reconciliación deshabilitada no registra el job")
  void should_not_register_job_when_sync_is_disabled() {
    new ApplicationContextRunner()
        .withUserConfiguration(StockProjectionConfiguration.class)
        .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
        .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
        .withBean(TraceContext.class, TraceContext::noop)
        .withPropertyValues("catalog.stock-sync.enabled=false")
        .run(
            context -> {
              assertThat(context).doesNotHaveBean(StockReconciliationJob.class);
              assertThat(context).hasSingleBean(StockProjection.class);
            });
  }

  @Test
  @DisplayName("Reconciliación habilitada por defecto")
  void should_enable_job_when_setting_is_missing() throws Exception {
    var condition =
        StockProjectionConfiguration.class
            .getDeclaredMethod("stockReconciliationJob", JdbcTemplate.class, StockProjection.class)
            .getAnnotation(ConditionalOnProperty.class);
    assertThat(condition.matchIfMissing()).isTrue();
  }
}
