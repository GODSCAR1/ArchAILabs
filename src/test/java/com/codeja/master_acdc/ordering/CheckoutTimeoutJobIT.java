package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CheckoutTimeoutJobIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  @DisplayName("Pasada procesa solo compras vencidas")
  void should_process_only_due_sagas_when_running_one_pass() {
    UUID before = staged(reserving(AT.minus(1, ChronoUnit.MICROS)));
    UUID exact = staged(reserving(AT));
    UUID future = staged(reserving(AT.plus(1, ChronoUnit.MINUTES)));
    stock(PRODUCT, 10);
    advanceClockTo(AT);

    checkoutTimeoutJob.runOnce();

    assertCompensated(before);
    assertCompensated(exact);
    assertUntouched(future, CheckoutState.RESERVING_STOCK);
    assertThat(deadline(future)).isEqualTo(AT.plus(1, ChronoUnit.MINUTES));
    assertThat(available(PRODUCT)).isEqualTo(10);
  }

  @ParameterizedTest
  @EnumSource(
      value = TerminalState.class,
      names = {"COMPLETED", "FAILED", "COMPENSATION_STUCK"})
  @DisplayName("Compras sin plazo no se relanzan automáticamente")
  void should_keep_unexpired_states_when_running_repeated_passes(TerminalState terminal) {
    UUID sagaId = staged(progressFor(terminal));
    String order = orderStatus(orderId(sagaId));
    int version = sagaVersion(sagaId);
    stock(PRODUCT, 10);
    advanceClockTo(AT.plus(Duration.ofDays(1)));

    checkoutTimeoutJob.runOnce();
    checkoutTimeoutJob.runOnce();

    assertUntouched(sagaId, terminal.state());
    assertThat(sagaVersion(sagaId)).isEqualTo(version);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo(order);
    assertThat(available(PRODUCT)).isEqualTo(10);
  }

  private void assertCompensated(UUID sagaId) {
    assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
    assertThat(sagaReason(sagaId)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(deadline(sagaId)).isEqualTo(AT.plusSeconds(10));
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isEqualTo(1);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
  }

  private void assertUntouched(UUID sagaId, CheckoutState state) {
    assertThat(sagaState(sagaId)).isEqualTo(state.name());
    assertThat(sagaVersion(sagaId)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, sagaId)).isZero();
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
  }

  private UUID staged(CheckoutProgress progress) {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    return stagedSaga(UUID.randomUUID(), order.id(), progress);
  }

  private static CheckoutProgress progressFor(TerminalState terminal) {
    return switch (terminal) {
      case COMPLETED -> completed();
      case FAILED -> failed(CheckoutFailureReason.PAYMENT_TIMEOUT);
      case COMPENSATION_STUCK -> stuck();
    };
  }

  private enum TerminalState {
    COMPLETED(CheckoutState.COMPLETED),
    FAILED(CheckoutState.FAILED),
    COMPENSATION_STUCK(CheckoutState.COMPENSATION_STUCK);

    private final CheckoutState state;

    TerminalState(CheckoutState state) {
      this.state = state;
    }

    CheckoutState state() {
      return state;
    }
  }
}
