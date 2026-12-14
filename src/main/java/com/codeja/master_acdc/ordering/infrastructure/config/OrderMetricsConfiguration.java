package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderMetrics;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability.MicrometerOrderMetricsAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderingOutboxPendingCount;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Ensamblado técnico de la telemetría del proceso raíz. Cada contexto cuenta solo sus tablas; aquí
 * se suman las contribuciones aprobadas para el único gauge, sin que Pedidos consulte persistencia
 * ajena.
 */
@Configuration(proxyBeanMethods = false)
public class OrderMetricsConfiguration {

  @Bean("orderingOutboxPending")
  LongSupplier orderingOutboxPending(JdbcTemplate jdbc) {
    return new OrderingOutboxPendingCount(jdbc);
  }

  @Bean
  LongSupplier pendingOutbox(
      @Qualifier("orderingOutboxPending") LongSupplier ordering,
      @Qualifier("billingOutboxPending") LongSupplier billing,
      @Qualifier("inventoryOutboxPending") LongSupplier inventory) {
    return () -> ordering.getAsLong() + billing.getAsLong() + inventory.getAsLong();
  }

  @Bean
  OrderMetrics orderMetrics(
      MeterRegistry registry, @Qualifier("pendingOutbox") LongSupplier pendingOutbox) {
    return new MicrometerOrderMetricsAdapter(registry, pendingOutbox);
  }
}
