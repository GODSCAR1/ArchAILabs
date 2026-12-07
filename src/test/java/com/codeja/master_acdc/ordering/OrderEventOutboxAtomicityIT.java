package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

class OrderEventOutboxAtomicityIT extends OrderEventSupport {

  @Test
  @DisplayName("Revertir una creación no deja pedido reserva ni evento")
  void should_rollback_order_stock_and_event_when_creation_fails_after_append() {
    failAfter(OrderPlaced.class);
    assertThatThrownBy(this::create).hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from orders where customer_id = ?
                """,
                Integer.class,
                customer))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from outbox_event where payload->>'customerId' = ?
                """,
                Integer.class,
                customer.toString()))
        .isZero();
    assertThat(stock()).isEqualTo(10);
  }

  @ParameterizedTest
  @ValueSource(strings = {"cancellation", "refund"})
  @DisplayName("Revertir una transición conserva estado versión e historial anterior")
  void should_keep_previous_history_when_command_rolls_back(String action) throws Exception {
    boolean refund = "refund".equals(action);
    UUID id = refund ? paid(create()) : legacyPending();
    var previous = history(id);
    int stockBefore = stock();
    failAfter(refund ? OrderRefunded.class : OrderCancelled.class);
    assertThatThrownBy(() -> command(id, action))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    if (refund) {
      assertState(id, "PAID", 2);
    } else {
      assertState(id, "PENDING", 1);
    }
    assertThat(history(id)).isEqualTo(previous);
    assertThat(stock()).isEqualTo(stockBefore);
  }

  @Test
  @DisplayName("Fallo al confirmar por respuesta conserva PENDING y el progreso anterior")
  void should_keep_pending_and_progress_when_confirmation_event_fails() throws Exception {
    UUID id = create();
    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    doThrow(new IllegalStateException("publish failed")).when(spiedOrderEvents).publish(anyList());

    assertThatThrownBy(() -> handleReply.handle(new CheckoutReply.PaymentCaptured(id)))
        .isInstanceOf(IllegalStateException.class);

    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(orderStatus(id)).isEqualTo("PENDING");
    assertHistory(id, "placed");
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_rollback_cancellation_when_history_insert_fails() throws Exception {
    UUID id = legacyPending();
    doAnswer(
            call -> {
              jdbc.execute(
                  """
                  alter table outbox_event add constraint s21_fail_history
                  check (event_type <> 'order.cancelled.v1') not valid
                  """);
              return call.callRealMethod();
            })
        .when(spiedOrderEvents)
        .publish(argThat(events -> events.stream().anyMatch(OrderCancelled.class::isInstance)));
    assertThatThrownBy(() -> command(id, "cancellation"))
        .hasCauseInstanceOf(DataIntegrityViolationException.class)
        .hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class);
    assertState(id, "PENDING", 1);
    assertThat(history(id)).isEmpty();
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_rollback_state_and_history_when_stock_release_fails() throws Exception {
    UUID id = legacyPending();
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new DataIntegrityViolationException("release failed after updating stock");
            })
        .when(spiedInventory)
        .release(any());
    assertThatThrownBy(() -> command(id, "cancellation"))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    assertState(id, "PENDING", 1);
    assertThat(history(id)).isEmpty();
    assertThat(stock()).isEqualTo(8);
  }

  private UUID legacyPending() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", id, product);
    jdbc.update("update stock set available = 8 where product_id = ?", product);
    return id;
  }

  private void failAfter(Class<? extends OrderEvent> type) {
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new DataIntegrityViolationException("failure after durable append");
            })
        .when(spiedOrderEvents)
        .publish(argThat(events -> events.stream().anyMatch(type::isInstance)));
  }

  private void assertState(UUID id, String state, int version) {
    assertThat(
            jdbc.queryForMap(
                """
                select status, version from orders where id = ?
                """,
                id))
        .containsEntry("status", state)
        .containsEntry("version", version);
  }
}
