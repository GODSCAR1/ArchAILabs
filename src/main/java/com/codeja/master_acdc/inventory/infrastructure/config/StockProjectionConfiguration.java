package com.codeja.master_acdc.inventory.infrastructure.config;

import com.codeja.master_acdc.inventory.api.ServiceTokens;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.port.StockAvailability;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.http.CatalogStockClient;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.http.StockProjectionAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockAvailabilityAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

@Configuration
@EnableScheduling
@ImportHttpServices(group = "catalog-stock", types = CatalogStockClient.class)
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
  StockAvailability stockAvailability(NamedParameterJdbcTemplate jdbc) {
    return new StockAvailabilityAdapter(jdbc);
  }

  @Bean
  StockProjection stockProjection(StockAvailability stock, CatalogStockClient catalog) {
    return new StockProjectionAdapter(stock, catalog);
  }

  @Bean
  RestClientHttpServiceGroupConfigurer stockBearerConfigurer(ServiceTokens tokens) {
    return groups ->
        groups
            .filterByName("catalog-stock")
            .forEachClient(
                (group, client) ->
                    client.requestInterceptor(
                        (request, body, execution) -> {
                          request.getHeaders().setBearerAuth(tokens.issue());
                          return execution.execute(request, body);
                        }));
  }
}
