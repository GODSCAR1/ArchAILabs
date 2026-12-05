package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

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
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.support.KafkaHeaders;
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
  @DisplayName(
      "Fallo inesperado de ventas diarias va al DLT tras tres reintentos y continúa la partición")
  void should_send_unexpected_daily_sales_failure_to_dlt_when_four_failures_occur() {
    seedOrderRows();
    Instant at = Instant.parse("2031-01-13T10:00:00Z");
    UUID target = UUID.randomUUID();
    UUID sentinel = UUID.randomUUID();
    stubDailyUnexpected(target);
    var ordersBefore = jdbc.queryForList("select * from orders");
    int stockBefore = jdbc.queryForObject("select available from stock", Integer.class);

    publishRawConfirmed(0, target, at, new BigDecimal("10.10"));
    publishRawConfirmed(0, sentinel, at.plusSeconds(1), new BigDecimal("20.20"));

    Optional<ConsumerRecord<String, byte[]>> copy =
        awaitDlt(target.toString(), Duration.ofSeconds(30));
    assertThat(copy).isPresent();
    assertThat(originalGroup(copy.get())).isEqualTo("daily-sales-projector");
    assertThat(awaitDlt(sentinel.toString(), Duration.ofSeconds(2))).isEmpty();

    awaitOrderProjections();
    assertThat(day("2031-01-13")).containsEntry("paidOrderCount", 1L);
    assertThat(total("2031-01-13")).isEqualByComparingTo("20.20");
    assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isEqualTo(1);
    assertThat(jdbc.queryForList("select * from orders")).isEqualTo(ordersBefore);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class))
        .isEqualTo(stockBefore);
    verify(spiedDailySalesProjection, times(4))
        .project(argThat(event -> event.header().orderId().equals(target)));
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
  void should_keep_daily_sales_progress_when_mongo_is_unavailable() {
    seedOrderRows();
    Instant at = Instant.parse("2031-01-12T10:00:00Z");
    UUID target = UUID.randomUUID();
    UUID sentinel = UUID.randomUUID();
    AtomicBoolean storageDown = new AtomicBoolean(true);
    stubDailyFailure(storageDown, target);
    var ordersBefore = jdbc.queryForList("select * from orders");
    int stockBefore = jdbc.queryForObject("select available from stock", Integer.class);
    try {
      publishRawConfirmed(0, target, at, new BigDecimal("10.10"));
      awaitDailyAttempts(target);
      publishRawConfirmed(0, sentinel, at.plusSeconds(1), new BigDecimal("20.20"));

      assertThat(awaitDlt(target.toString(), Duration.ofSeconds(2))).isEmpty();
      assertThat(day("2031-01-12")).isNull();
      assertThat(mongo.getCollection(CONTRIBUTIONS).countDocuments()).isZero();
      assertThat(jdbc.queryForList("select * from orders")).isEqualTo(ordersBefore);
      assertThat(jdbc.queryForObject("select available from stock", Integer.class))
          .isEqualTo(stockBefore);

      storageDown.set(false);
      awaitOrderProjections();
      assertThat(day("2031-01-12")).containsEntry("paidOrderCount", 2L);
      assertThat(total("2031-01-12")).isEqualByComparingTo("30.30");
      assertThat(awaitDlt(target.toString(), Duration.ofSeconds(2))).isEmpty();
    } finally {
      storageDown.set(false);
    }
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

  private void publishRawConfirmed(int partition, UUID order, Instant at, BigDecimal amount) {
    String message =
        JSON.createObjectNode()
            .put("eventId", UUID.randomUUID().toString())
            .put("type", "OrderConfirmed")
            .put("version", 1)
            .put("occurredAt", at.toString())
            .put("orderId", order.toString())
            .put("aggregateVersion", 3)
            .set("payload", confirmedPayload("PAYING", "PAID", amount))
            .toString();
    publishRaw(partition, order.toString(), message.getBytes(StandardCharsets.UTF_8));
  }

  private void stubDailyFailure(AtomicBoolean storageDown, UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (storageDown.get() && event.header().orderId().equals(orderId)) {
                throw new DataAccessResourceFailureException("mongo down");
              }
              return invocation.callRealMethod();
            })
        .when(spiedDailySalesProjection)
        .project(any());
  }

  private void stubDailyUnexpected(UUID orderId) {
    doAnswer(
            invocation -> {
              OrderProjectionEvent event = invocation.getArgument(0);
              if (event.header().orderId().equals(orderId)) {
                throw new IllegalStateException("unexpected daily sales failure");
              }
              return invocation.callRealMethod();
            })
        .when(spiedDailySalesProjection)
        .project(any());
  }

  private void awaitDailyAttempts(UUID orderId) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                verify(spiedDailySalesProjection, atLeast(4))
                    .project(argThat(event -> event.header().orderId().equals(orderId))));
  }

  private static String originalGroup(ConsumerRecord<String, byte[]> copy) {
    return new String(
        copy.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP).value(),
        StandardCharsets.UTF_8);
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
