package com.codeja.master_acdc.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.web.client.RestClientException;

class StockReconciliationIT extends IntegrationTest {
  @Autowired private StockReconciliationJob job;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ScheduledTaskHolder tasks;
  @Autowired private Environment environment;

  @Test
  @DisplayName("Reconciliación periódica recupera fallo")
  void should_publish_all_batches_when_reconciliation_recovers() {
    var ids = new ArrayList<UUID>();
    for (int i = 0; i < 101; i++) {
      UUID id = UUID.randomUUID();
      ids.add(id);
      jdbc.update("insert into stock (product_id, available) values (?, ?)", id, i);
    }
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(503)));
    assertThatThrownBy(job::synchronizeStock).isInstanceOf(RestClientException.class);
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(204)));
    job.synchronizeStock();
    var requests = wiremock().find(putRequestedFor(urlEqualTo("/internal/catalog/stock")));
    assertThat(requests).hasSize(3);
    for (UUID id : ids) {
      assertThat(
              requests.stream()
                  .filter(request -> request.getBodyAsString().contains(id.toString()))
                  .count())
          .isGreaterThanOrEqualTo(1);
    }
    assertThat(jdbc.queryForObject("select count(*) from stock", Integer.class)).isEqualTo(101);
  }

  @Test
  @DisplayName("Inventario programa la reconciliación con el intervalo configurado")
  void should_schedule_reconciliation_when_sync_is_enabled() {
    assertThat(tasks.getScheduledTasks().stream().map(task -> task.getTask()))
        .filteredOn(task -> task.toString().endsWith("StockReconciliationJob.synchronizeStock"))
        .singleElement()
        .isInstanceOfSatisfying(
            FixedDelayTask.class,
            task -> {
              assertThat(task.getIntervalDuration())
                  .isEqualTo(
                      Duration.parse(
                          environment.getRequiredProperty("catalog.stock-sync.interval")));
              assertThat(task.getInitialDelayDuration())
                  .isEqualTo(
                      Duration.parse(
                          environment.getRequiredProperty("catalog.stock-sync.initial-delay")));
            });
  }
}
