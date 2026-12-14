package com.codeja.master_acdc.ordering;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutSagaStoreIT extends IntegrationTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID OTHER_SAGA = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID CUSTOMER = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID PRODUCT = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Lectura ausente no inventa progreso")
  void should_return_empty_when_saga_does_not_exist() {
    UUID order = persistedOrder();

    assertThat(spiedCheckoutSagas.load(SAGA)).isEmpty();
    assertThat(spiedCheckoutSagas.loadByOrderId(order)).isEmpty();
  }

  @Test
  @DisplayName("Snapshot completo se recarga sin perder decisiones")
  void should_round_trip_every_decision_when_saga_is_saved() {
    UUID order = persistedOrder();
    CheckoutSaga saga = placed(order);
    saga.on(new CheckoutReply.StockReserved(SAGA), NOW);
    saga.on(new CheckoutReply.PaymentDeclined(SAGA), NOW);

    int version = spiedCheckoutSagas.save(saga, 0);

    StoredCheckoutSaga stored = spiedCheckoutSagas.load(SAGA).orElseThrow();
    assertThat(version).isEqualTo(1);
    assertThat(stored.version()).isEqualTo(1);
    assertThat(stored.saga().state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(stored.saga().deadline()).contains(NOW.plusSeconds(10));
    assertThat(stored.saga().retries()).isZero();
    assertThat(stored.saga().reason()).contains(CheckoutFailureReason.PAYMENT_DECLINED);
    assertThat(stored.saga().compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(stored.saga().paymentRequested()).isTrue();
    assertThat(stored.saga().lines()).containsExactly(new OrderLine(PRODUCT, 2));
    assertThat(stored.saga().total()).isEqualByComparingTo("25.30");
    assertThat(stored.saga().currency()).isEqualTo(EUR);
    assertThat(stored.saga().policy()).isEqualTo(POLICY);
    StoredCheckoutSaga byOrder = spiedCheckoutSagas.loadByOrderId(order).orElseThrow();
    assertThat(byOrder.version()).isEqualTo(1);
    assertThat(byOrder.saga().snapshot()).isEqualTo(stored.saga().snapshot());
  }

  @Test
  @DisplayName("Guardar de nuevo incrementa la versión")
  void should_increment_version_when_progress_is_saved() {
    UUID order = persistedOrder();
    CheckoutSaga saga = placed(order);
    assertThat(spiedCheckoutSagas.save(saga, 0)).isEqualTo(1);
    Instant createdAt = spiedCheckoutSagas.load(SAGA).orElseThrow().createdAt();

    saga.on(new CheckoutReply.StockReserved(SAGA), NOW);

    assertThat(spiedCheckoutSagas.save(saga, 1)).isEqualTo(2);
    StoredCheckoutSaga stored = spiedCheckoutSagas.load(SAGA).orElseThrow();
    assertThat(stored.version()).isEqualTo(2);
    assertThat(stored.createdAt()).isEqualTo(createdAt);
    assertThat(stored.saga().state()).isEqualTo(CheckoutState.CAPTURING_PAYMENT);
  }

  @Test
  @DisplayName("Escritura obsoleta no sobrescribe al ganador")
  void should_reject_stale_write_when_version_does_not_match() {
    UUID order = persistedOrder();
    CheckoutSaga first = placed(order);
    spiedCheckoutSagas.save(first, 0);
    CheckoutSaga stale = spiedCheckoutSagas.load(SAGA).orElseThrow().saga();
    CheckoutSaga winner = spiedCheckoutSagas.load(SAGA).orElseThrow().saga();
    winner.on(new CheckoutReply.StockReserved(SAGA), NOW);
    spiedCheckoutSagas.save(winner, 1);

    assertThatThrownBy(() -> spiedCheckoutSagas.save(stale, 1))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    StoredCheckoutSaga stored = spiedCheckoutSagas.load(SAGA).orElseThrow();
    assertThat(stored.version()).isEqualTo(2);
    assertThat(stored.saga().state()).isEqualTo(CheckoutState.CAPTURING_PAYMENT);
  }

  @Test
  @DisplayName("Dos identidades no comparten un pedido")
  void should_reject_second_saga_when_order_already_has_one() {
    UUID order = persistedOrder();
    spiedCheckoutSagas.save(placed(order), 0);

    CheckoutSaga other =
        CheckoutSaga.place(
            new CheckoutData(
                OTHER_SAGA,
                order,
                List.of(new OrderLine(PRODUCT, 2)),
                new BigDecimal("25.30"),
                EUR),
            POLICY,
            NOW);

    assertThatThrownBy(() -> spiedCheckoutSagas.save(other, 0))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    assertThat(spiedCheckoutSagas.load(SAGA)).isPresent();
    assertThat(spiedCheckoutSagas.load(OTHER_SAGA)).isEmpty();
  }

  @Test
  @DisplayName("Revertir la transacción conserva al ganador")
  void should_keep_winner_when_losing_transaction_rolls_back() {
    UUID order = persistedOrder();
    spiedCheckoutSagas.save(placed(order), 0);
    TransactionTemplate transactions = new TransactionTemplate(manager);

    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      StoredCheckoutSaga stored = spiedCheckoutSagas.load(SAGA).orElseThrow();
                      stored.saga().on(new CheckoutReply.StockReserved(SAGA), NOW);
                      spiedCheckoutSagas.save(stored.saga(), stored.version());
                      throw new IllegalStateException("rollback");
                    }))
        .isInstanceOf(IllegalStateException.class);

    StoredCheckoutSaga stored = spiedCheckoutSagas.load(SAGA).orElseThrow();
    assertThat(stored.version()).isEqualTo(1);
    assertThat(stored.saga().state()).isEqualTo(CheckoutState.RESERVING_STOCK);
  }

  private UUID persistedOrder() {
    Order order = Order.place(CUSTOMER, List.of(new OrderLine(PRODUCT, 2)), CREATION);
    spiedOrders.save(order);
    return order.id();
  }

  private static CheckoutSaga placed(UUID orderId) {
    return CheckoutSaga.place(
        new CheckoutData(
            SAGA, orderId, List.of(new OrderLine(PRODUCT, 2)), new BigDecimal("25.30"), EUR),
        POLICY,
        NOW);
  }
}
