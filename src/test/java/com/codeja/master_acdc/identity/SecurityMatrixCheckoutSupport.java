package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.CheckoutCommandKafkaRelay;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonContent;

/** Fixtures y snapshot del checkout de la matriz, sin configuración de contexto propia. */
abstract class SecurityMatrixCheckoutSupport extends IdentityIntegrationSupport {
  @Autowired private JdbcTemplate checkoutJdbc;
  @Autowired private StartCheckoutUseCase startCheckout;
  @Autowired private HandleCheckoutReplyUseCase handleReply;
  @Autowired private CheckoutCommandKafkaRelay checkoutRelay;
  @Autowired private InventoryCheckoutKafkaRelay inventoryRelay;

  void seedCheckout(UUID orderId, UUID productId, String state) {
    if ("FAILED".equals(state)) {
      checkoutJdbc.update("update stock set available = 0 where product_id = ?", productId);
    }
    startCheckout.start(
        new StartCheckoutCommand(
            orderId, orderId, new BigDecimal("200.00"), Currency.getInstance("COP")));
    if (!"RESERVING_STOCK".equals(state)) {
      checkoutRelay.publishPending();
      awaitProjectionConsumers();
      inventoryRelay.publishPending();
      awaitProjectionConsumers();
      checkoutRelay.publishPending();
      awaitProjectionConsumers();
    }
    if ("COMPLETED".equals(state)) {
      handleReply.handle(new CheckoutReply.PaymentCaptured(orderId));
      // Lab S22 paso 10 (ADR 0022): tras el cobro se espera la factura; COMPLETED llega con ella.
      handleReply.handle(new CheckoutReply.InvoiceIssued(orderId));
    }
    assertThat(spiedCheckoutSagas.load(orderId).orElseThrow().saga().state().name())
        .isEqualTo(state);
    String orderState =
        switch (state) {
          case "RESERVING_STOCK", "CAPTURING_PAYMENT" -> "PENDING";
          case "COMPLETED" -> "PAID";
          case "FAILED" -> "REJECTED";
          default -> throw new IllegalArgumentException("Unexpected fixture state: " + state);
        };
    assertThat(
            checkoutJdbc.queryForObject(
                "select status from orders where id = ?", String.class, orderId))
        .isEqualTo(orderState);
    assertThat(
            checkoutJdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, productId))
        .isEqualTo("FAILED".equals(state) ? 0 : "RESERVING_STOCK".equals(state) ? 10 : 8);
  }

  void clearCheckoutFixtures(UUID customer, UUID foreignCustomer) {
    checkoutJdbc.update(
        """
        delete from checkout_command_outbox where saga_id in (
          select id from checkout_saga where order_id in (
            select id from orders where customer_id in (?, ?)))
        """,
        customer,
        foreignCustomer);
    checkoutJdbc.update(
        """
        delete from checkout_saga where order_id in (
          select id from orders where customer_id in (?, ?))
        """,
        customer,
        foreignCustomer);
  }

  CheckoutSnapshot checkoutSnapshot() {
    return new CheckoutSnapshot(
        checkoutJdbc.queryForList("select * from checkout_saga order by id"),
        checkoutJdbc.queryForList("select * from checkout_command_outbox order by id"));
  }

  void assertCreatedCheckout(CheckoutSnapshot expected, UUID orderId, UUID productId) {
    var saga = checkoutJdbc.queryForMap("select * from checkout_saga where id = ?", orderId);
    assertInitialSaga(saga, orderId, productId);
    var commands =
        checkoutJdbc.queryForList(
            "select * from checkout_command_outbox where saga_id = ? order by id", orderId);
    assertThat(commands).hasSize(1);
    assertReserveStock(commands.getFirst(), orderId, productId);
    expected.sagas().add(saga);
    expected.commands().add(commands.getFirst());
  }

  private void assertInitialSaga(Map<String, Object> saga, UUID orderId, UUID productId) {
    assertThat(saga)
        .hasSize(15)
        .containsAllEntriesOf(
            Map.of(
                "id",
                orderId,
                "order_id",
                orderId,
                "total",
                new BigDecimal("200.00"),
                "currency",
                "COP",
                "state",
                "RESERVING_STOCK",
                "version",
                1,
                "retries",
                0,
                "payment_requested",
                false))
        .containsEntry("reason", null)
        .containsEntry("compensation_step", null);
    assertInitialSagaDocuments(saga, orderId, productId);
  }

  private void assertInitialSagaDocuments(Map<String, Object> saga, UUID orderId, UUID productId) {
    assertThat(new JsonContent(saga.get("lines").toString()))
        .isStrictlyEqualTo("[{\"productId\":\"" + productId + "\",\"quantity\":2}]");
    assertThat(new JsonContent(saga.get("policy").toString()))
        .isStrictlyEqualTo(
            """
            {"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
             "refundTimeout":"PT30S","releaseTimeout":"PT10S",
             "invoiceTimeout":"PT30S"}
            """);
    assertThat(saga.get("created_at")).isNotNull().isEqualTo(saga.get("updated_at"));
    Timestamp placedAt =
        checkoutJdbc.queryForObject(
            """
            select occurred_at from outbox_event
            where aggregate_id = ? and event_type = 'order.placed.v1'
            """,
            Timestamp.class,
            orderId);
    assertThat(((Timestamp) saga.get("deadline")).toInstant())
        .isBetween(placedAt.toInstant().plusSeconds(10), spiedClock.instant().plusSeconds(10));
  }

  private void assertReserveStock(Map<String, Object> command, UUID orderId, UUID productId) {
    assertThat(command)
        .hasSize(8)
        .containsEntry("saga_id", orderId)
        .containsEntry("topic", "inventory.checkout-commands")
        .containsEntry("published_at", null);
    // Lab S26 (V23): el comando guarda el contexto W3C de la petición que creó la compra.
    assertThat((String) command.get("traceparent")).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
    assertThat(((Number) command.get("id")).longValue()).isPositive();
    assertThat(command.get("event_id")).isInstanceOf(UUID.class);
    assertThat(command.get("occurred_at")).isInstanceOf(Timestamp.class);
    Instant occurredAt = ((Timestamp) command.get("occurred_at")).toInstant();
    assertThat(occurredAt).isBeforeOrEqualTo(spiedClock.instant());
    assertThat(new JsonContent(command.get("message").toString()))
        .isStrictlyEqualTo(
            """
            {"eventId":"%s","type":"ReserveStock","version":1,"occurredAt":"%s",
             "sagaId":"%s","orderId":"%s",
             "payload":{"lines":[{"productId":"%s","quantity":2}]}}
            """
                .formatted(command.get("event_id"), occurredAt, orderId, orderId, productId));
  }

  record CheckoutSnapshot(List<Map<String, Object>> sagas, List<Map<String, Object>> commands) {
    CheckoutSnapshot copy() {
      return new CheckoutSnapshot(new ArrayList<>(sagas), new ArrayList<>(commands));
    }

    void assertSame(CheckoutSnapshot other) {
      assertThat(other.sagas()).containsExactlyElementsOf(sagas);
      assertThat(other.commands()).containsExactlyElementsOf(commands);
    }
  }
}
