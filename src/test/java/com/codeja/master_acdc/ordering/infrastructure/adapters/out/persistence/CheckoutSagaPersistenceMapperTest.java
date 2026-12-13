package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutTimeout;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CheckoutSagaPersistenceMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @ParameterizedTest(name = "{0}")
  @MethodSource("decisions")
  @DisplayName("Recargar conserva todas las decisiones")
  void should_preserve_every_decision_when_reloading_saga(String name, CheckoutSaga saga) {
    CheckoutSagaRow row = CheckoutSagaPersistenceMapper.toRow(saga);

    CheckoutSaga restored = CheckoutSagaPersistenceMapper.toDomain(row);

    assertThat(restored.snapshot()).isEqualTo(saga.snapshot());
    assertThat(restored.pullCommands()).isEmpty();
    assertThatThrownBy(() -> restored.lines().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("Recargar conserva el instante de creación")
  void should_keep_created_at_when_mapping_stored_saga() {
    CheckoutSaga saga = fresh(new BigDecimal("25.30"));

    StoredCheckoutSaga stored =
        CheckoutSagaPersistenceMapper.toStored(CheckoutSagaPersistenceMapper.toRow(saga), 3, T0);

    assertThat(stored.version()).isEqualTo(3);
    assertThat(stored.createdAt()).isEqualTo(T0);
    assertThat(stored.saga().snapshot()).isEqualTo(saga.snapshot());
  }

  @Test
  void should_keep_exact_amount_and_policy_when_round_tripping_a_placed_saga() {
    CheckoutSaga saga = fresh(new BigDecimal("25.3000"));

    CheckoutSaga restored =
        CheckoutSagaPersistenceMapper.toDomain(CheckoutSagaPersistenceMapper.toRow(saga));

    assertThat(restored.total()).isEqualByComparingTo("25.3000");
    assertThat(restored.currency()).isEqualTo(Currency.getInstance("EUR"));
    assertThat(restored.policy()).isEqualTo(POLICY);
    assertThat(restored.lines()).containsExactly(new OrderLine(PRODUCT, 2));
  }

  private static Stream<Arguments> decisions() {
    return Stream.of(
        Arguments.of("reservando", fresh(new BigDecimal("25.30"))),
        Arguments.of("cobrando", reserved()),
        Arguments.of("esperando factura", issuing(2)),
        Arguments.of("completada", completed()),
        Arguments.of("completada tras reintentos", completedAfterRetries()),
        Arguments.of("devolviendo", refunding()),
        Arguments.of("liberando", releasing()),
        Arguments.of("fallo por stock", rejected(CheckoutFailureReason.INSUFFICIENT_STOCK)),
        Arguments.of("fallo por producto", rejected(CheckoutFailureReason.UNKNOWN_PRODUCT)),
        Arguments.of("fallo por inventario", rejected(CheckoutFailureReason.INVENTORY_TIMEOUT)),
        Arguments.of("fallo por pago", failedAfterRelease(CheckoutFailureReason.PAYMENT_DECLINED)),
        Arguments.of(
            "fallo por timeout de pago", failedAfterRelease(CheckoutFailureReason.PAYMENT_TIMEOUT)),
        Arguments.of("atascada devolviendo", exhausted(refunding())),
        Arguments.of("atascada liberando", exhausted(releasing())));
  }

  private static CheckoutSaga fresh(BigDecimal total) {
    return CheckoutSaga.place(
        new CheckoutData(
            SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2)), total, Currency.getInstance("EUR")),
        POLICY,
        T0);
  }

  private static CheckoutSaga reserved() {
    CheckoutSaga saga = fresh(new BigDecimal("25.30"));
    saga.on(new CheckoutReply.StockReserved(SAGA), T0);
    return saga;
  }

  private static CheckoutSaga issuing(int retries) {
    CheckoutSaga saga = reserved();
    saga.pullCommands();
    saga.on(new CheckoutReply.PaymentCaptured(SAGA), T0);
    for (int attempt = 0; attempt < retries; attempt++) {
      Instant deadline = saga.deadline().orElseThrow();
      saga.on(new CheckoutTimeout(SAGA), deadline);
      saga.pullCommands();
      saga.pullEvents();
    }
    return saga;
  }

  private static CheckoutSaga completed() {
    CheckoutSaga saga = issuing(0);
    saga.pullCommands();
    saga.pullEvents();
    saga.on(new CheckoutReply.InvoiceIssued(SAGA), T0.plusSeconds(60));
    return saga;
  }

  private static CheckoutSaga completedAfterRetries() {
    CheckoutSaga saga = issuing(5);
    saga.pullCommands();
    saga.pullEvents();
    saga.on(new CheckoutReply.InvoiceIssued(SAGA), T0.plusSeconds(60));
    return saga;
  }

  private static CheckoutSaga releasing() {
    CheckoutSaga saga = reserved();
    saga.on(new CheckoutReply.PaymentDeclined(SAGA), T0);
    return saga;
  }

  private static CheckoutSaga refunding() {
    CheckoutSaga saga = reserved();
    saga.on(new CheckoutTimeout(SAGA), T0.plusSeconds(31));
    return saga;
  }

  private static CheckoutSaga rejected(CheckoutFailureReason reason) {
    CheckoutSaga saga = fresh(new BigDecimal("25.30"));
    saga.on(new CheckoutReply.StockRejected(SAGA, reason), T0);
    return saga;
  }

  private static CheckoutSaga failedAfterRelease(CheckoutFailureReason reason) {
    CheckoutSaga saga = reason == CheckoutFailureReason.PAYMENT_TIMEOUT ? refunding() : releasing();
    if (reason == CheckoutFailureReason.PAYMENT_TIMEOUT) {
      saga.on(new CheckoutReply.PaymentRefunded(SAGA), T0);
    }
    saga.on(new CheckoutReply.StockReleased(SAGA), T0);
    return saga;
  }

  private static CheckoutSaga exhausted(CheckoutSaga saga) {
    for (int attempt = 0; attempt < 4; attempt++) {
      Instant deadline = saga.deadline().orElseThrow();
      saga.on(new CheckoutTimeout(SAGA), deadline.plusSeconds(1));
    }
    return saga;
  }
}
