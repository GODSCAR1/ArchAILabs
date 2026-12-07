package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutOverdueSagasIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  @DisplayName("Búsqueda de vencidas respeta el instante exacto")
  void should_find_due_identifiers_when_deadline_is_reached() {
    UUID before = due(AT.minus(1, ChronoUnit.MICROS));
    UUID exact = due(AT);
    UUID after = due(AT.plus(1, ChronoUnit.MICROS));

    assertThat(spiedCheckoutSagas.findOverdue(AT, 50))
        .containsExactly(before, exact)
        .doesNotContain(after);
  }

  @Test
  @DisplayName("Búsqueda de vencidas acota y ordena por plazo")
  void should_limit_and_order_candidates_when_more_than_fifty_are_due() {
    List<UUID> created = new ArrayList<>();
    for (int index = 0; index < 60; index++) {
      created.add(due(AT.plus(index, ChronoUnit.MICROS)));
    }
    List<UUID> expected = created.stream().limit(50).toList();

    List<UUID> found = spiedCheckoutSagas.findOverdue(AT.plus(1, ChronoUnit.SECONDS), 50);

    assertThat(found).hasSize(50).containsExactlyElementsOf(expected);
    assertThat(found)
        .isSortedAccordingTo(
            Comparator.comparing((UUID sagaId) -> deadline(sagaId))
                .thenComparing(Comparator.naturalOrder()));
  }

  @Test
  @DisplayName("Búsqueda de vencidas excluye estados sin plazo")
  void should_exclude_sagas_when_deadline_is_absent_or_future() {
    Order completedOrder = pendingOrder(line());
    stagedSaga(UUID.randomUUID(), completedOrder.id(), completed());
    Order failedOrder = pendingOrder(line());
    stagedSaga(UUID.randomUUID(), failedOrder.id(), failed(CheckoutFailureReason.PAYMENT_DECLINED));
    Order stuckOrder = pendingOrder(line());
    stagedSaga(UUID.randomUUID(), stuckOrder.id(), stuck());
    UUID future = due(AT.plus(1, ChronoUnit.HOURS));

    assertThat(spiedCheckoutSagas.findOverdue(AT, 50)).isEmpty();
    assertThat(spiedCheckoutSagas.findOverdue(AT.plus(1, ChronoUnit.MINUTES), 50))
        .doesNotContain(future);
  }

  @Test
  @DisplayName("Reclamación concurrente salta la compra bloqueada")
  void should_skip_claimed_saga_when_another_transaction_holds_lock() throws Exception {
    UUID claimed = due(AT);
    UUID other = due(AT);
    TransactionTemplate transactions = new TransactionTemplate(manager);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<?> holder =
          pool.submit(
              () ->
                  transactions.executeWithoutResult(
                      status -> {
                        assertThat(spiedCheckoutSagas.loadOverdue(claimed, AT)).isPresent();
                        locked.countDown();
                        await(release);
                      }));
      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      transactions.executeWithoutResult(
          status -> {
            assertThat(spiedCheckoutSagas.loadOverdue(claimed, AT)).isEmpty();
            assertThat(spiedCheckoutSagas.loadOverdue(other, AT)).isPresent();
          });

      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  @DisplayName("Reclamación revertida libera el bloqueo")
  void should_release_claim_when_transaction_rolls_back() {
    UUID sagaId = due(AT);
    TransactionTemplate transactions = new TransactionTemplate(manager);

    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      assertThat(spiedCheckoutSagas.loadOverdue(sagaId, AT)).isPresent();
                      throw new IllegalStateException("rollback");
                    }))
        .isInstanceOf(IllegalStateException.class);

    transactions.executeWithoutResult(
        status -> assertThat(spiedCheckoutSagas.loadOverdue(sagaId, AT)).isPresent());
  }

  @Test
  @DisplayName("Reclamación ausente o ya no vencida no devuelve progreso")
  void should_return_empty_when_candidate_is_missing_or_no_longer_due() {
    UUID future = due(AT.plus(1, ChronoUnit.HOURS));
    UUID advanced = due(AT);
    replaceProgress(advanced, reserving(AT.plus(1, ChronoUnit.HOURS)));

    assertThat(spiedCheckoutSagas.loadOverdue(UUID.randomUUID(), AT)).isEmpty();
    assertThat(spiedCheckoutSagas.loadOverdue(future, AT)).isEmpty();
    assertThat(spiedCheckoutSagas.loadOverdue(advanced, AT)).isEmpty();
  }

  private UUID due(Instant deadline) {
    Order order = pendingOrder(line());
    return stagedSaga(UUID.randomUUID(), order.id(), reserving(deadline));
  }

  private static List<OrderLine> line() {
    return List.of(new OrderLine(PRODUCT, 2));
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while holding the claim", interrupted);
    }
  }
}
