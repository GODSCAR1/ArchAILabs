package com.codeja.master_acdc.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.http.CatalogStockClient;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.http.StockProjectionAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockAvailabilityAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReconciliationJob;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import javax.sql.DataSource;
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
  @Autowired private DataSource dataSource;
  @Autowired private CatalogStockClient catalog;
  @Autowired private tools.jackson.databind.ObjectMapper json;

  @Test
  @DisplayName("Actualización periódica de stock")
  void should_query_and_publish_by_batch_when_stock_exceeds_batch_size() {
    for (int i = 0; i < 101; i++) {
      jdbc.update("insert into stock (product_id, available) values (?, ?)", UUID.randomUUID(), i);
    }
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(204)));
    var counting = new CountingJdbcTemplate(dataSource);
    var availability = new CountingNamedJdbcTemplate(dataSource);
    var projection =
        new StockProjectionAdapter(new StockAvailabilityAdapter(availability), catalog);
    new StockReconciliationJob(counting, projection).synchronizeStock();
    // Sustituye la aserción de consultas del job de catálogo (ADR 0017).
    assertThat(counting.queries).isEqualTo(3);
    assertThat(availability.queries).isEqualTo(2);
    var requests = wiremock().find(putRequestedFor(urlEqualTo("/internal/catalog/stock")));
    assertThat(requests).hasSize(2);
    assertThat(requests)
        .allSatisfy(
            request ->
                assertThat(json.readTree(request.getBodyAsString()).size())
                    .isLessThanOrEqualTo(100));
  }

  private static final class CountingJdbcTemplate extends JdbcTemplate {
    private int queries;

    CountingJdbcTemplate(DataSource dataSource) {
      super(dataSource);
    }

    @Override
    public <T> java.util.List<T> query(
        String sql, org.springframework.jdbc.core.RowMapper<T> rowMapper, Object... args) {
      queries++;
      return super.query(sql, rowMapper, args);
    }
  }

  private static final class CountingNamedJdbcTemplate
      extends org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate {
    private int queries;

    CountingNamedJdbcTemplate(DataSource dataSource) {
      super(dataSource);
    }

    @Override
    public <T> T query(
        String sql,
        java.util.Map<String, ?> parameters,
        org.springframework.jdbc.core.ResultSetExtractor<T> extractor) {
      queries++;
      return super.query(sql, parameters, extractor);
    }
  }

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

  @Test
  @DisplayName("El job de inventario publica el stock en cada ciclo")
  void should_publish_current_stock_when_scheduled_task_runs() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, ?)", id, 5);
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(204)));
    var task =
        tasks.getScheduledTasks().stream()
            .map(scheduled -> scheduled.getTask())
            .filter(
                scheduled ->
                    scheduled.toString().endsWith("StockReconciliationJob.synchronizeStock"))
            .findFirst()
            .orElseThrow();
    task.getRunnable().run();
    task.getRunnable().run();
    var requests = wiremock().find(putRequestedFor(urlEqualTo("/internal/catalog/stock")));
    assertThat(requests).hasSize(2);
    assertThat(requests)
        .allSatisfy(
            request -> {
              var item = json.readTree(request.getBodyAsString()).get(0);
              assertThat(item.get("productId").asString()).isEqualTo(id.toString());
              assertThat(item.get("available").asInt()).isEqualTo(5);
            });
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, id))
        .isEqualTo(5);
  }
}
