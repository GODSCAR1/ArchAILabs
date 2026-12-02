package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.DailySalesProjectionRunner;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel.DailySalesProjector;
import com.mongodb.client.MongoClients;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.node.ObjectNode;

class DailySalesProjectionRunnerIT extends OrderProjectionTestSupport {
  private static final String NAME = "daily-sales";
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";

  @Autowired private ProjectDailySales dailySales;

  @Autowired
  @Qualifier("dailySalesProjectionBatch") private OrderProjectionBatch dailyBatch;

  @Autowired private DailySalesProjectionRunner runner;

  @BeforeEach
  void seedDailySalesCheckpoint() {
    jdbc.update(
        """
        insert into projection_checkpoint (projection_name, last_event_id)
        values ('daily-sales', 0)
        """);
  }

  @Test
  void should_project_confirmation_when_runner_is_enabled() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("19.95")));
    projectionControl.setEnabled(true);
    runner.run();
    assertThat(checkpoint(NAME)).isEqualTo(1);
    assertThat(day("2026-12-01")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2026-12-01")).isEqualByComparingTo("19.95");
  }

  @Test
  void should_not_advance_progress_when_projection_is_paused() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("19.95")));
    projectionControl.setEnabled(false);
    dailyBatch.run();
    assertThat(checkpoint(NAME)).isZero();
    assertThat(mongo.getCollection(DAYS).countDocuments()).isZero();
  }

  @Test
  @DisplayName("Confirmación histórica sin importe registra incidencia")
  void should_register_one_failure_when_confirmation_has_no_amount() {
    appendConfirmed(confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z"));
    appendConfirmed(confirmed(UUID.randomUUID(), 3, "2026-12-01T11:00:00Z").putNull("fixedAmount"));
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(2);
    assertThat(failures()).containsOnly("missing-confirmed-amount");
    assertThat(mongo.getCollection(DAYS).countDocuments()).isZero();
    resetCheckpoint();
    process(NAME, dailySales::project, 100);
    assertThat(failures()).hasSize(2).containsOnly("missing-confirmed-amount");
  }

  @Test
  @DisplayName("Importe inválido no altera ventas")
  void should_reject_invalid_amounts_when_confirmation_is_consumed() {
    appendConfirmed(confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z").put("fixedAmount", -1));
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z").put("fixedAmount", "not-a-number"));
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("0.001")));
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("999999999999999999.99")));
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(4);
    assertThat(failures()).hasSize(4).containsOnly("invalid-confirmed-amount");
    assertThat(mongo.getCollection(DAYS).countDocuments()).isZero();
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
  }

  @Test
  void should_keep_other_projection_progress_when_daily_sales_advances() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("19.95")));
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(1);
    assertThat(checkpoint("order-summaries")).isZero();
    assertThat(checkpoint("order-details")).isZero();
  }

  @Test
  @DisplayName("Dos consumidores coordinados conservan todas las ventas")
  void should_count_each_sale_once_when_two_consumers_are_coordinated() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("10.10")));
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T11:00:00Z")
            .put("fixedAmount", new BigDecimal("20.20")));
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> process(NAME, dailySales::project, 100));
      var second = executor.submit(() -> process(NAME, dailySales::project, 100));
      assertThatCode(
              () -> {
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
              })
          .doesNotThrowAnyException();
    }
    assertThat(day("2026-12-01")).containsEntry("paidOrderCount", 2L);
    assertThat(total("2026-12-01")).isEqualByComparingTo("30.30");
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isEqualTo(2);
  }

  @Test
  @DisplayName("Reintento repara una escritura parcial")
  void should_repair_partial_write_when_confirmation_is_retried() {
    var order = UUID.randomUUID();
    mongo.insert(
        new Document("_id", order)
            .append("paymentVersion", 3)
            .append("occurredAt", Date.from(Instant.parse("2026-12-01T10:00:00Z")))
            .append("saleDay", "2026-12-01")
            .append("fixedAmount", new Decimal128(new BigDecimal("19.95"))),
        CONTRIBUTIONS);
    appendConfirmed(
        confirmed(order, 3, "2026-12-01T10:00:00Z").put("fixedAmount", new BigDecimal("19.95")));
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(1);
    assertThat(day("2026-12-01")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2026-12-01")).isEqualByComparingTo("19.95");
  }

  @Test
  @DisplayName("Fallo de progreso repite sin duplicar")
  void should_keep_one_sale_when_progress_rolls_back_and_confirmation_is_repeated() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("19.95")));
    assertThatThrownBy(
            () ->
                process(
                    NAME,
                    event -> {
                      dailySales.project(event);
                      throw new IllegalStateException("simulated-progress-failure");
                    },
                    100))
        .isInstanceOf(IllegalStateException.class);
    assertThat(checkpoint(NAME)).isZero();
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(1);
    assertThat(day("2026-12-01")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2026-12-01")).isEqualByComparingTo("19.95");
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isEqualTo(1);
  }

  @Test
  @DisplayName("Fallo al registrar incidencia impide avanzar")
  void should_not_advance_progress_when_failure_record_cannot_be_stored() {
    appendConfirmed(confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z"));
    jdbc.execute(
        "alter table projection_failure add constraint reject_failure check (false) not valid");
    try {
      assertThatThrownBy(() -> process(NAME, dailySales::project, 100))
          .isInstanceOf(DataAccessException.class);
      assertThat(checkpoint(NAME)).isZero();
    } finally {
      jdbc.execute("alter table projection_failure drop constraint reject_failure");
    }
    process(NAME, dailySales::project, 100);
    assertThat(checkpoint(NAME)).isEqualTo(1);
    assertThat(failures()).containsExactly("missing-confirmed-amount");
  }

  @Test
  void should_not_classify_storage_failure_as_invalid_event_when_mongo_is_unavailable() {
    appendConfirmed(
        confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z")
            .put("fixedAmount", new BigDecimal("19.95")));
    try (var unavailable =
        MongoClients.create(
            "mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=100&connectTimeoutMS=100")) {
      var projector =
          new DailySalesProjector(new MongoTemplate(unavailable, "ordering"), CONTRIBUTIONS, DAYS);
      assertThatThrownBy(() -> process(NAME, projector::project, 100))
          .isInstanceOf(DataAccessException.class);
    }
    assertThat(checkpoint(NAME)).isZero();
    assertThat(failures()).isEmpty();
  }

  private void resetCheckpoint() {
    jdbc.update(
        "update projection_checkpoint set last_event_id = 0 where projection_name = ?", NAME);
  }

  private List<String> failures() {
    return jdbc.queryForList(
        "select error from projection_failure where projection_name = ?", String.class, NAME);
  }

  private Document day(String saleDay) {
    return mongo.findById(saleDay, Document.class, DAYS);
  }

  private BigDecimal total(String saleDay) {
    var document = day(saleDay);
    assertThat(document).isNotNull();
    Object amount = document.get("totalAmount");
    return amount instanceof Decimal128 decimal ? decimal.bigDecimalValue() : (BigDecimal) amount;
  }

  private long appendConfirmed(ObjectNode payload) {
    return jdbc.queryForObject(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, created_at)
        values (?, ?, 'order.confirmed.v1', cast(? as jsonb), ?, now() - interval '3 seconds')
        returning id
        """,
        Long.class,
        UUID.fromString(payload.path("orderId").asText()),
        payload.path("aggregateVersion").asInt(),
        JSON.writeValueAsString(payload),
        Timestamp.from(Instant.parse(payload.path("occurredAt").asText())));
  }

  private static ObjectNode confirmed(UUID order, int version, String occurredAt) {
    return JSON.createObjectNode()
        .put("type", "order.confirmed.v1")
        .put("orderId", order.toString())
        .put("aggregateVersion", version)
        .put("occurredAt", occurredAt)
        .put("fromStatus", "PAYING")
        .put("toStatus", "PAID");
  }
}
