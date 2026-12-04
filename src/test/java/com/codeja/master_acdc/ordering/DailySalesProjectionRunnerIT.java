package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.index.Index;
import tools.jackson.databind.node.ObjectNode;

class DailySalesProjectionRunnerIT extends OrderProjectionTestSupport {
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";
  private static final String DAILY_PROJECTOR = "dailySalesProjectionListener";

  @Autowired private ProjectDailySales dailySales;

  @Test
  void should_project_confirmation_when_runner_is_enabled() {
    Instant at = Instant.parse("2031-01-01T10:00:00Z");
    publishConfirmed(UUID.randomUUID(), at, new BigDecimal("19.95"));
    awaitOrderProjections();
    assertThat(day("2031-01-01")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2031-01-01")).isEqualByComparingTo("19.95");
  }

  @Test
  void should_not_advance_progress_when_projection_is_paused() {
    Instant at = Instant.parse("2031-01-02T10:00:00Z");
    stopListener(DAILY_PROJECTOR);
    try {
      publishConfirmed(UUID.randomUUID(), at, new BigDecimal("19.95"));
      publishPendingEvents();
      assertThat(day("2031-01-02")).isNull();
      assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
    } finally {
      startListener(DAILY_PROJECTOR);
    }
    awaitOrderProjections();
    assertThat(day("2031-01-02")).containsEntry("paidOrderCount", 1L);
  }

  @Test
  @DisplayName("Dos consumidores coordinados conservan todas las ventas")
  void should_count_each_sale_once_when_two_consumers_are_coordinated() {
    Instant at = Instant.parse("2031-01-03T10:00:00Z");
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first =
          executor.submit(() -> dailySales.project(confirmed(UUID.randomUUID(), at, "10.10")));
      var second =
          executor.submit(() -> dailySales.project(confirmed(UUID.randomUUID(), at, "20.20")));
      assertThatCode(
              () -> {
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
              })
          .doesNotThrowAnyException();
    }
    assertThat(day("2031-01-03")).containsEntry("paidOrderCount", 2L);
    assertThat(total("2031-01-03")).isEqualByComparingTo("30.30");
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isEqualTo(2);
  }

  @Test
  @DisplayName("Reintento repara una escritura parcial")
  void should_repair_partial_write_when_confirmation_is_retried() {
    UUID order = UUID.randomUUID();
    Instant at = Instant.parse("2031-01-04T10:00:00Z");
    mongo.insert(
        new Document("_id", order)
            .append("paymentVersion", 3)
            .append("occurredAt", Date.from(at))
            .append("saleDay", "2031-01-04")
            .append("fixedAmount", new Decimal128(new BigDecimal("19.95"))),
        CONTRIBUTIONS);
    publishConfirmed(order, at, new BigDecimal("19.95"));
    awaitOrderProjections();
    assertThat(day("2031-01-04")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2031-01-04")).isEqualByComparingTo("19.95");
  }

  @Test
  @DisplayName("Fallo de progreso repite sin duplicar")
  void should_keep_one_sale_when_progress_rolls_back_and_confirmation_is_repeated() {
    Instant at = Instant.parse("2031-01-05T10:00:00Z");
    long row = publishConfirmed(UUID.randomUUID(), at, new BigDecimal("19.95"));
    awaitOrderProjections();
    jdbc.update("update outbox_event set published_at = null where id = ?", row);
    awaitOrderProjections();
    assertThat(day("2031-01-05")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2031-01-05")).isEqualByComparingTo("19.95");
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isEqualTo(1);
  }

  @Test
  @DisplayName("Confirmación histórica sin importe registra incidencia")
  void should_register_one_failure_when_confirmation_has_no_amount() {
    UUID order = UUID.randomUUID();
    Instant at = Instant.parse("2031-01-06T10:00:00Z");
    publish(order, 3, "OrderConfirmed", at, transitionPayload("PAYING", "PAID"));
    awaitOrderProjections();
    assertThat(awaitDlt(order.toString(), Duration.ofSeconds(10))).isPresent();
    assertThat(day("2031-01-06")).isNull();
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
  }

  @Test
  @DisplayName("Importe inválido no altera ventas")
  void should_reject_invalid_amounts_when_confirmation_is_consumed() {
    Instant at = Instant.parse("2031-01-07T10:00:00Z");
    var orders = new java.util.ArrayList<UUID>();
    orders.add(publishInvalidAmount(at, JSON.createObjectNode().put("fixedAmount", -1)));
    orders.add(
        publishInvalidAmount(at, JSON.createObjectNode().put("fixedAmount", "not-a-number")));
    orders.add(publishInvalidAmount(at, JSON.createObjectNode().put("fixedAmount", 0.001)));
    orders.add(
        publishInvalidAmount(
            at,
            JSON.createObjectNode().put("fixedAmount", new BigDecimal("999999999999999999.99"))));
    awaitOrderProjections();
    for (UUID order : orders) {
      assertThat(awaitDlt(order.toString(), Duration.ofSeconds(10))).isPresent();
    }
    assertThat(day("2031-01-07")).isNull();
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
  }

  @Test
  void should_keep_other_projection_progress_when_daily_sales_advances() {
    UUID order = UUID.randomUUID();
    Instant at = Instant.parse("2031-01-08T10:00:00Z");
    stopListener(DAILY_PROJECTOR);
    try {
      publishConfirmed(order, at, new BigDecimal("19.95"));
      publishPendingEvents();
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> mongo.findById(order, Document.class, "order_details") != null);
      assertThat(day("2031-01-08")).isNull();
    } finally {
      startListener(DAILY_PROJECTOR);
    }
    awaitOrderProjections();
    assertThat(day("2031-01-08")).containsEntry("paidOrderCount", 1L);
  }

  @Test
  @DisplayName("Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa")
  void should_not_advance_progress_when_failure_record_cannot_be_stored() throws Exception {
    String key = UUID.randomUUID().toString();
    Instant at = Instant.parse("2031-01-09T10:00:00Z");
    setDltMaxMessageBytes("1");
    try {
      publishRaw(5, key, confirmedMessage(key, at).getBytes(StandardCharsets.UTF_8));
      assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
    } finally {
      setDltMaxMessageBytes("1048588");
    }
    assertThat(awaitDlt(key, Duration.ofSeconds(30))).isPresent();
    assertThat(day("2031-01-09")).isNull();
  }

  @Test
  @DisplayName("Fallo al registrar incidencia impide avanzar")
  void should_not_record_sale_when_confirmation_without_amount_is_rejected() {
    Instant at = Instant.parse("2031-01-11T10:00:00Z");
    var rejected =
        new OrderProjectionEvent(
            new OrderProjectionEvent.Header("order.confirmed.v1", UUID.randomUUID(), 3, at),
            OrderStatus.PAID,
            Optional.empty(),
            Optional.empty());
    assertThatThrownBy(() -> dailySales.project(rejected))
        .isInstanceOf(OrderProjectionRejectedException.class);
    assertThat(day("2031-01-11")).isNull();
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
  }

  @Test
  @DisplayName("Mongo caído no manda eventos al topic de fallos y al volver se proyectan")
  void should_not_classify_storage_failure_as_invalid_event_when_mongo_is_unavailable() {
    Instant at = Instant.parse("2031-01-10T10:00:00Z");
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    mongo
        .indexOps(CONTRIBUTIONS)
        .ensureIndex(
            new Index().on("saleDay", Sort.Direction.ASC).unique().named("test_unique_sale_day"));
    try {
      publishConfirmed(first, at, new BigDecimal("10.10"));
      publishConfirmed(second, at, new BigDecimal("20.20"));
      publishPendingEvents();
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> mongo.getCollection(CONTRIBUTIONS).countDocuments() == 1);
      UUID loser = mongo.findById(first, Document.class, CONTRIBUTIONS) == null ? first : second;
      assertThat(awaitDlt(loser.toString(), Duration.ofSeconds(2))).isEmpty();
    } finally {
      mongo.indexOps(CONTRIBUTIONS).dropIndex("test_unique_sale_day");
    }
    awaitOrderProjections();
    assertThat(day("2031-01-10")).containsEntry("paidOrderCount", 2L);
    assertThat(total("2031-01-10")).isEqualByComparingTo("30.30");
  }

  private UUID publishInvalidAmount(Instant at, ObjectNode amount) {
    UUID order = UUID.randomUUID();
    ObjectNode payload = transitionPayload("PAYING", "PAID");
    payload.setAll(amount);
    publish(order, 3, "OrderConfirmed", at, payload);
    return order;
  }

  private long publishConfirmed(UUID order, Instant at, BigDecimal amount) {
    return publish(order, 3, "OrderConfirmed", at, confirmedPayload("PAYING", "PAID", amount));
  }

  private String confirmedMessage(String key, Instant at) {
    return JSON.createObjectNode()
        .put("eventId", UUID.randomUUID().toString())
        .put("type", "OrderConfirmed")
        .put("version", 1)
        .put("occurredAt", at.toString())
        .put("orderId", key)
        .put("aggregateVersion", 3)
        .set("payload", transitionPayload("PAYING", "PAID"))
        .toString();
  }

  private ObjectNode transitionPayload(String from, String to) {
    return JSON.createObjectNode().put("fromStatus", from).put("toStatus", to);
  }

  private ObjectNode confirmedPayload(String from, String to, BigDecimal amount) {
    ObjectNode payload = transitionPayload(from, to).put("fixedAmount", amount);
    payload.putArray("lines").addObject().put("productId", product.toString()).put("quantity", 3);
    return payload;
  }

  static OrderProjectionEvent confirmed(UUID order, Instant at, String amount) {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header("order.confirmed.v1", order, 3, at),
        OrderStatus.PAID,
        Optional.empty(),
        Optional.of(amount));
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
}
