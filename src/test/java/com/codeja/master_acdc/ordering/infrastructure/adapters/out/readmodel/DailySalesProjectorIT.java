package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class DailySalesProjectorIT extends IntegrationTest {
  private static final String CONTRIBUTIONS = "daily_sales_contributions";
  private static final String DAYS = "daily_sales";
  @Autowired private ProjectDailySales projector;
  @Autowired private MongoTemplate mongo;

  @Test
  @DisplayName("Dos pedidos del mismo día suman sus ventas")
  void should_add_sales_when_two_orders_are_confirmed_the_same_day() {
    project(confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z", "10.10"));
    project(confirmed(UUID.randomUUID(), 3, "2026-12-01T11:00:00Z", "20.20"));
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("30.30");
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(2);
    assertThat(mongo.findAll(DailySalesContributionDocument.class, CONTRIBUTIONS)).hasSize(2);
  }

  @Test
  @DisplayName("Medianoche UTC separa las ventas")
  void should_split_sales_when_confirmations_cross_utc_midnight() {
    project(confirmed(UUID.randomUUID(), 3, "2026-12-01T23:59:59Z", "10.00"));
    project(confirmed(UUID.randomUUID(), 3, "2026-12-02T00:00:00Z", "20.00"));
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(1);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("10.00");
    assertThat(day("2026-12-02").paidOrderCount()).isEqualTo(1);
    assertThat(amount(day("2026-12-02"))).isEqualByComparingTo("20.00");
    assertThat(mongo.findById("2026-12-05", DailySalesDocument.class, DAYS)).isNull();
  }

  @Test
  @DisplayName("Confirmación duplicada cuenta una sola venta")
  void should_count_once_when_confirmation_is_duplicated() {
    var order = UUID.randomUUID();
    var event = confirmed(order, 3, "2026-12-01T10:00:00Z", "19.95");
    project(event);
    project(event);
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(1);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("19.95");
    assertThat(mongo.findAll(DailySalesContributionDocument.class, CONTRIBUTIONS)).hasSize(1);
  }

  @Test
  @DisplayName("Confirmación y eventos antiguos llegan fuera de orden")
  void should_keep_one_sale_when_confirmation_arrives_before_older_events() {
    var order = UUID.randomUUID();
    project(confirmed(order, 3, "2026-12-01T10:00:00Z", "25.30"));
    project(transition("order.payment-started.v1", order, 2, OrderStatus.PAYING));
    project(transition("order.placed.v1", order, 1, OrderStatus.PENDING));
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(1);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("25.30");
  }

  @Test
  @DisplayName("Reembolso llega antes de la confirmación")
  void should_count_sale_when_refund_arrives_before_confirmation() {
    var order = UUID.randomUUID();
    project(transition("order.refunded.v1", order, 4, OrderStatus.REFUNDED));
    project(confirmed(order, 3, "2026-12-01T10:00:00Z", "19.95"));
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(1);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("19.95");
  }

  @Test
  @DisplayName("Cancelación y reembolso no restan ventas")
  void should_keep_gross_sales_when_later_transitions_arrive() {
    var first = UUID.randomUUID();
    var second = UUID.randomUUID();
    project(confirmed(first, 3, "2026-12-01T10:00:00Z", "12.00"));
    project(confirmed(second, 3, "2026-12-01T11:00:00Z", "18.00"));
    project(transition("order.cancelled.v1", first, 4, OrderStatus.CANCELLED));
    project(transition("order.refunded.v1", second, 4, OrderStatus.REFUNDED));
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(2);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("30.00");
  }

  @Test
  @DisplayName("Eventos sin confirmación no crean ventas")
  void should_create_no_sales_when_transitions_are_not_confirmations() {
    var order = UUID.randomUUID();
    project(transition("order.placed.v1", order, 1, OrderStatus.PENDING));
    project(transition("order.imported.v1", order, 1, OrderStatus.PAID));
    project(transition("order.payment-started.v1", order, 2, OrderStatus.PAYING));
    project(transition("order.payment-abandoned.v1", order, 3, OrderStatus.PENDING));
    assertThat(mongo.findAll(DailySalesDocument.class, DAYS)).isEmpty();
    assertThat(mongo.findAll(DailySalesContributionDocument.class, CONTRIBUTIONS)).isEmpty();
  }

  @Test
  void should_keep_exact_amounts_when_sales_are_zero_and_have_two_decimals() {
    project(confirmed(UUID.randomUUID(), 3, "2026-12-01T10:00:00Z", "0.00"));
    project(confirmed(UUID.randomUUID(), 3, "2026-12-01T11:00:00Z", "12345678901234567.89"));
    assertThat(day("2026-12-01").paidOrderCount()).isEqualTo(2);
    assertThat(amount(day("2026-12-01"))).isEqualByComparingTo("12345678901234567.89");
    project(confirmed(UUID.randomUUID(), 3, "2026-12-02T10:00:00Z", "0.10"));
    project(confirmed(UUID.randomUUID(), 3, "2026-12-02T11:00:00Z", "0.20"));
    assertThat(amount(day("2026-12-02"))).isEqualByComparingTo("0.30");
  }

  private void project(OrderProjectionEvent event) {
    projector.project(event);
  }

  private DailySalesDocument day(String saleDay) {
    return mongo.findById(saleDay, DailySalesDocument.class, DAYS);
  }

  private static BigDecimal amount(DailySalesDocument document) {
    assertThat(document).isNotNull();
    return document.totalAmount();
  }

  private static OrderProjectionEvent confirmed(
      UUID order, int version, String occurredAt, String amount) {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header(
            "order.confirmed.v1", order, version, Instant.parse(occurredAt)),
        OrderStatus.PAID,
        Optional.empty(),
        Optional.of(amount));
  }

  private static OrderProjectionEvent transition(
      String type, UUID order, int version, OrderStatus status) {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header(
            type, order, version, Instant.parse("2026-12-01T08:00:00Z")),
        status,
        Optional.empty(),
        Optional.empty());
  }
}
