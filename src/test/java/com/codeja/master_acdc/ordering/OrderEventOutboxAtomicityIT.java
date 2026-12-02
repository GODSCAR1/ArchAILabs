package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.ordering.application.port.ConfirmOrderCommand;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

class OrderEventOutboxAtomicityIT extends OrderEventSupport {
  @Autowired private OrderPaymentPhasesUseCase phases;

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
  void should_keep_previous_paid_history_when_command_rolls_back(String action) throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    var previous = history(id);
    failAfter(
        "cancellation".equals(action)
            ? OrderCancelled.class
            : com.codeja.master_acdc.ordering.domain.event.OrderRefunded.class);
    assertThatThrownBy(() -> command(id, action))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    assertState(id, "PAID", 3);
    assertThat(history(id)).isEqualTo(previous);
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  @DisplayName("Fallar la confirmación final conserva el pago iniciado previo")
  void should_keep_committed_start_when_final_confirmation_fails() throws Exception {
    UUID id = create();
    failAfter(OrderConfirmed.class);
    assertThatThrownBy(() -> command(id, "confirmation"))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    assertState(id, "PAYING", 2);
    assertHistory(id, "placed", "payment-started");
    assertThat(stock()).isEqualTo(8);
    assertThat(oldConfirmationCount(id)).isZero();
  }

  @Test
  void should_not_consume_version_when_start_rolls_back() throws Exception {
    UUID id = create();
    var previous = history(id);
    failAfter(OrderPaymentStarted.class);
    assertThatThrownBy(() -> phases.start(new ConfirmOrderCommand(id, customer), BigDecimal.TEN))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertState(id, "PENDING", 1);
    assertThat(history(id)).isEqualTo(previous);
    assertThat(
            jdbc.queryForObject(
                """
                select payment_amount from orders where id = ?
                """,
                BigDecimal.class,
                id))
        .isNull();
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_keep_start_and_attempt_when_abandonment_rolls_back() throws Exception {
    UUID id = create();
    phases.start(new ConfirmOrderCommand(id, customer), BigDecimal.TEN);
    var previous = history(id);
    failAfter(OrderPaymentAbandoned.class);
    assertThatThrownBy(() -> phases.abandon(new ConfirmOrderCommand(id, customer), true))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertState(id, "PAYING", 2);
    assertThat(history(id)).isEqualTo(previous);
    assertThat(
            jdbc.queryForObject(
                """
                select payment_attempt from orders where id = ?
                """,
                Integer.class,
                id))
        .isZero();
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_rollback_both_outboxes_when_old_confirmation_insert_fails() throws Exception {
    UUID id = create();
    doAnswer(
            call -> {
              jdbc.execute(
                  """
                  alter table order_confirmation_outbox add constraint s21_fail_old_outbox
                  check (false) not valid
                  """);
              return call.callRealMethod();
            })
        .when(spiedOrderEvents)
        .publish(argThat(events -> events.stream().anyMatch(OrderConfirmed.class::isInstance)));
    assertThatThrownBy(() -> command(id, "confirmation"))
        .hasCauseInstanceOf(DataIntegrityViolationException.class)
        .hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class);
    assertState(id, "PAYING", 2);
    assertHistory(id, "placed", "payment-started");
    assertThat(oldConfirmationCount(id)).isZero();
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_rollback_cancellation_when_history_insert_fails() throws Exception {
    UUID id = create();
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
    assertHistory(id, "placed");
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_rollback_state_and_history_when_stock_release_fails() throws Exception {
    UUID id = create();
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
    assertHistory(id, "placed");
    assertThat(stock()).isEqualTo(8);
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

  private int oldConfirmationCount(UUID id) {
    return jdbc.queryForObject(
        """
        select count(*) from order_confirmation_outbox where order_id = ?
        """,
        Integer.class,
        id);
  }
}
