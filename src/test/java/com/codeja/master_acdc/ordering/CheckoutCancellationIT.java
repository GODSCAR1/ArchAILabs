package com.codeja.master_acdc.ordering;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.ResultActions;

/** Cancelación de compras orquestadas: bloqueo semántico, legado y guard atómico de escritura. */
class CheckoutCancellationIT extends CheckoutHttpSupport {
  private static final String NOT_CANCELLABLE =
      "https://api.master-acdc.dev/problems/order-not-cancellable";
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Test
  @DisplayName("Cancelación mientras el pago está en curso")
  void should_reject_cancellation_when_payment_is_in_progress() throws Exception {
    Order order = checkoutOrder(2);
    UUID saga = order.id();
    start(saga, order, "100.00");
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    var before = purchaseSnapshot();

    rejected(cancel(order.id()));

    before.assertSame(purchaseSnapshot());
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);

    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(available(product)).isEqualTo(8);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(events(order.id())).containsExactly("order.confirmed.v1");
  }

  @Test
  @DisplayName("Cancelar esperando reserva no cancela el pedido")
  void should_not_cancel_when_waiting_for_stock() throws Exception {
    Order order = checkoutOrder(2);
    UUID saga = order.id();
    start(saga, order, "100.00");
    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    var before = purchaseSnapshot();

    rejected(cancel(order.id()));

    before.assertSame(purchaseSnapshot());
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(product)).isEqualTo(8);
    assertThat(orderStatus(order.id())).isEqualTo("PENDING");
  }

  @Test
  @DisplayName("Cancelar esperando pago permite el rechazo posterior")
  void should_allow_later_payment_rejection_when_cancellation_is_rejected() throws Exception {
    Order order = checkoutOrder(2);
    UUID saga = order.id();
    start(saga, order, "100.00");
    settleCheckout();
    rejected(cancel(order.id()));

    sendReply(CheckoutKafka.paymentDeclined(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
    assertThat(available(product)).isEqualTo(10);
    assertThat(events(order.id())).containsExactly("order.rejected.v1");
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutState.class,
      names = {"REFUNDING_PAYMENT", "RELEASING_STOCK", "COMPENSATION_STUCK"})
  @DisplayName("Cancelar durante compensación no altera la compra")
  void should_preserve_checkout_when_cancellation_arrives_during_compensation(CheckoutState state)
      throws Exception {
    Order order = checkoutOrder(2);
    seedSaga(order, state);
    var before = purchaseSnapshot();

    rejected(cancel(order.id()));

    before.assertSame(purchaseSnapshot());
    assertThat(sagaState(order.id())).isEqualTo(state.name());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("Cancelar una compra terminada no cambia sus efectos")
  void should_preserve_finished_purchase_when_cancellation_is_rejected(boolean completed)
      throws Exception {
    Order order = checkoutOrder(2);
    UUID saga = order.id();
    if (!completed) {
      jdbc.update("update stock set available = 1 where product_id = ?", product);
    }
    start(saga, order, "100.00");
    settleCheckout();
    if (completed) {
      sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    }
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo(completed ? "COMPLETED" : "FAILED");
    String status = orderStatus(order.id());
    int stock = available(product);
    var before = purchaseSnapshot();

    rejected(cancel(order.id()));

    before.assertSame(purchaseSnapshot());
    assertThat(orderStatus(order.id())).isEqualTo(status);
    assertThat(available(product)).isEqualTo(stock);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("Pedido PAID no admite cancelación con ni sin SAGA")
  void should_preserve_paid_order_when_cancellation_has_or_has_no_saga(boolean orchestrated)
      throws Exception {
    UUID id = orchestrated ? orchestratedPaid() : legacyPaid(2);
    assertThat(orderStatus(id)).isEqualTo("PAID");
    if (orchestrated) {
      assertThat(sagaState(id)).isEqualTo("COMPLETED");
    } else {
      assertThat(sagaState(id)).isNull();
    }
    var before = purchaseSnapshot();

    rejected(cancel(id));

    before.assertSame(purchaseSnapshot());
    assertThat(orderStatus(id)).isEqualTo("PAID");
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, id)).isEqualTo(orchestrated ? 1 : 0);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isEqualTo(orchestrated ? 1 : 0);
    assertNoAuthorizations();
  }

  @Test
  @DisplayName("Pedido PENDING anterior sin SAGA conserva cancelación")
  void should_cancel_legacy_pending_when_no_checkout_exists() throws Exception {
    UUID id = legacyPending(3);

    cancel(id)
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"2\""))
        .andExpect(jsonPath("$.status").value("CANCELLED"))
        .andExpect(jsonPath("$.customerId").doesNotExist());

    assertThat(orderStatus(id)).isEqualTo("CANCELLED");
    assertThat(available(product)).isEqualTo(10);
    assertThat(events(id)).containsExactly("order.cancelled.v1");
    assertThat(jdbc.queryForObject("select count(*) from checkout_command_outbox", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("El UPDATE rechaza una comprobación previa obsoleta")
  void should_reject_cancellation_at_write_time_when_checkout_lookup_is_stale() throws Exception {
    Order order = checkoutOrder(2);
    start(order.id(), order, "100.00");
    doReturn(Optional.empty()).when(spiedCheckoutSagas).loadByOrderId(order.id());
    var before = purchaseSnapshot();

    rejected(cancel(order.id()));

    before.assertSame(purchaseSnapshot());
    assertThat(sagaState(order.id())).isEqualTo("RESERVING_STOCK");
  }

  private Order checkoutOrder(int quantity) {
    Order order = Order.place(customer, List.of(new OrderLine(product, quantity)), CREATION);
    spiedOrders.save(order);
    return order;
  }

  private UUID legacyPending(int quantity) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,?)",
        id,
        product,
        quantity);
    jdbc.update("update stock set available = ? where product_id = ?", 10 - quantity, product);
    return id;
  }

  private UUID orchestratedPaid() {
    Order order = checkoutOrder(2);
    UUID saga = order.id();
    start(saga, order, "100.00");
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();
    return saga;
  }

  private UUID legacyPaid(int quantity) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PAID')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,?)",
        id,
        product,
        quantity);
    jdbc.update("update stock set available = ? where product_id = ?", 10 - quantity, product);
    return id;
  }

  private void seedSaga(Order order, CheckoutState state) {
    CheckoutFailure failure =
        switch (state) {
          case REFUNDING_PAYMENT ->
              CheckoutFailure.compensating(
                  CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT);
          case RELEASING_STOCK, COMPENSATION_STUCK ->
              CheckoutFailure.compensating(
                  CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.RELEASE_STOCK);
          default -> throw new IllegalArgumentException("not a compensation state: " + state);
        };
    boolean stuck = state == CheckoutState.COMPENSATION_STUCK;
    Optional<Instant> deadline = stuck ? Optional.empty() : Optional.of(NOW.plusSeconds(30));
    CheckoutProgress progress = new CheckoutProgress(state, deadline, stuck ? 3 : 0, failure, true);
    CheckoutData data =
        new CheckoutData(
            order.id(), order.id(), order.lines(), new BigDecimal("100.00"), currency());
    spiedCheckoutSagas.save(CheckoutSaga.restore(new CheckoutSnapshot(data, POLICY, progress)), 0);
  }

  private static Currency currency() {
    return Currency.getInstance("COP");
  }

  private ResultActions cancel(UUID id) throws Exception {
    return mvc.perform(
        post("/api/orders/{id}/cancellation", id).header("Authorization", "Bearer " + bearer));
  }

  private void rejected(ResultActions result) throws Exception {
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.type").value(NOT_CANCELLABLE));
  }
}
