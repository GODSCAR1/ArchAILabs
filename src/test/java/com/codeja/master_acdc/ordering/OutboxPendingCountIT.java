package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

class OutboxPendingCountIT extends IntegrationTest {
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Autowired
  @Qualifier("orderingOutboxPending") private LongSupplier ordering;

  @Autowired
  @Qualifier("billingOutboxPending") private LongSupplier billing;

  @Autowired
  @Qualifier("inventoryOutboxPending") private LongSupplier inventory;

  @Test
  @DisplayName("Pedidos cuenta solo sus outboxes pendientes")
  void should_count_only_pending_ordering_outboxes_when_rows_exist() {
    UUID product = UUID.randomUUID();
    runSql(
        pendingOrderEvent(product, 1),
        pendingOrderEvent(product, 2),
        "insert into outbox_event (aggregate_id, aggregate_version, event_type, payload,"
            + " occurred_at) values ('"
            + product
            + "', 3, 'order.paid.v1', '{}'::jsonb, now())",
        "insert into outbox_event (aggregate_id, aggregate_version, event_type, payload,"
            + " occurred_at, message, published_at) values ('"
            + product
            + "', 4, 'order.paid.v1', '{}'::jsonb, now(), '{}'::jsonb, now())");
    UUID sagaId = saga();
    runSql(
        "insert into checkout_command_outbox (saga_id, event_id, occurred_at, topic, message)"
            + " values ('"
            + sagaId
            + "', '"
            + UUID.randomUUID()
            + "', now(), 'inventory.checkout-commands', '{}'::jsonb)",
        "insert into checkout_command_outbox (saga_id, event_id, occurred_at, topic, message,"
            + " published_at) values ('"
            + sagaId
            + "', '"
            + UUID.randomUUID()
            + "', now(), 'inventory.checkout-commands', '{}'::jsonb, now())");

    assertThat(ordering.getAsLong()).isEqualTo(3L);
  }

  @Test
  @DisplayName("Facturación cuenta solo su outbox pendiente")
  void should_count_only_pending_billing_outbox_when_rows_exist() {
    UUID saga = UUID.randomUUID();
    runSql(
        pendingBilling(saga),
        pendingBilling(UUID.randomUUID()),
        "insert into billing_checkout_outbox (saga_id, event_id, occurred_at, message,"
            + " published_at) values ('"
            + saga
            + "', '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb, now())");

    assertThat(billing.getAsLong()).isEqualTo(2L);
  }

  @Test
  @DisplayName("Inventario cuenta solo sus dos outboxes pendientes")
  void should_count_only_pending_inventory_outboxes_when_rows_exist() {
    UUID product = UUID.randomUUID();
    runSql(
        "insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message)"
            + " values ('"
            + UUID.randomUUID()
            + "', '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb)",
        "insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message,"
            + " published_at) values ('"
            + UUID.randomUUID()
            + "', '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb, now())",
        pendingStock(product, 1L),
        "insert into inventory_stock_outbox (product_id, stock_version, event_id, occurred_at,"
            + " message, published_at) values ('"
            + product
            + "', 2, '"
            + UUID.randomUUID()
            + "', now(), '{}'::jsonb, now())");

    assertThat(inventory.getAsLong()).isEqualTo(2L);
  }

  @Test
  @DisplayName("Tablas vacías no inventan pendientes")
  void should_return_zero_when_tables_are_empty() {
    assertThat(ordering.getAsLong()).isZero();
    assertThat(billing.getAsLong()).isZero();
    assertThat(inventory.getAsLong()).isZero();
  }

  private UUID saga() {
    Order order =
        Order.place(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            OrderFixtures.CREATION);
    spiedOrders.save(order);
    UUID sagaId = UUID.randomUUID();
    spiedCheckoutSagas.save(
        CheckoutSaga.place(
            new CheckoutData(
                sagaId,
                order.id(),
                List.of(new OrderLine(UUID.randomUUID(), 1)),
                new BigDecimal("10.00"),
                EUR),
            POLICY,
            OrderFixtures.NOW),
        0);
    return sagaId;
  }

  private static String pendingOrderEvent(UUID product, int version) {
    return "insert into outbox_event (aggregate_id, aggregate_version, event_type, payload,"
        + " occurred_at, message) values ('"
        + product
        + "', "
        + version
        + ", 'order.paid.v1', '{}'::jsonb, now(), '{}'::jsonb)";
  }

  private static String pendingBilling(UUID saga) {
    return "insert into billing_checkout_outbox (saga_id, event_id, occurred_at, message)"
        + " values ('"
        + saga
        + "', '"
        + UUID.randomUUID()
        + "', now(), '{}'::jsonb)";
  }

  private static String pendingStock(UUID product, long version) {
    return "insert into inventory_stock_outbox (product_id, stock_version, event_id, occurred_at,"
        + " message) values ('"
        + product
        + "', "
        + version
        + ", '"
        + UUID.randomUUID()
        + "', now(), '{}'::jsonb)";
  }
}
