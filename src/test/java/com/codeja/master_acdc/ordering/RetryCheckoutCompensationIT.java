package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;

class RetryCheckoutCompensationIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @ParameterizedTest
  @EnumSource(CompensationStep.class)
  @DisplayName("ADMIN reactiva exclusivamente la compensación atascada")
  void should_relaunch_only_the_stuck_step_when_admin_requests_retry(CompensationStep step)
      throws Exception {
    UUID sagaId = stuckSaga(step);
    UUID orderId = orderId(sagaId);
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");

    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", orderId)
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isAccepted())
        .andExpect(header().string("Location", "/api/orders/" + orderId + "/support"))
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(""));

    assertThat(sagaState(sagaId))
        .isEqualTo(
            step == CompensationStep.REFUND_PAYMENT ? "REFUNDING_PAYMENT" : "RELEASING_STOCK");
    assertThat(sagaReason(sagaId)).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(sagaVersion(sagaId)).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "select retries from checkout_saga where id = ?", Integer.class, sagaId))
        .isZero();
    assertThat(progressRows(orderId))
        .extracting(ProgressRow::step)
        .containsExactly(
            "COMPENSATION_RELAUNCHED",
            step == CompensationStep.REFUND_PAYMENT ? "REFUND_STARTED" : "RELEASE_STARTED");
    assertThat(progressRows(orderId)).extracting(ProgressRow::sagaVersion).containsOnly(2);
    assertThat(orderStatus(orderId)).isEqualTo("PENDING");
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutState.class,
      names = "COMPENSATION_STUCK",
      mode = EnumSource.Mode.EXCLUDE)
  @DisplayName("Relanzamiento fuera de atasco no tiene efectos")
  void should_reject_when_saga_is_not_stuck_and_keep_rows_unchanged(CheckoutState state)
      throws Exception {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stagedSaga(UUID.randomUUID(), order.id(), progress(state));
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");
    var before = purchaseSnapshot();

    assertNotStuck(admin, order.id());
    before.assertSame(purchaseSnapshot());
    assertNotStuck(admin, order.id());
    before.assertSame(purchaseSnapshot());
  }

  @Test
  @DisplayName("Relanzamiento sin compra no crea una")
  void should_reject_when_order_has_no_checkout() throws Exception {
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");
    var before = purchaseSnapshot();

    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", "not-a-uuid")
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    before.assertSame(purchaseSnapshot());

    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", UUID.randomUUID())
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    before.assertSame(purchaseSnapshot());

    Order existing = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    var withOrder = purchaseSnapshot();
    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", existing.id())
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    withOrder.assertSame(purchaseSnapshot());
  }

  private void assertNotStuck(String admin, UUID orderId) throws Exception {
    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", orderId)
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/checkout-compensation-not-stuck"));
  }

  private static CheckoutProgress progress(CheckoutState state) {
    Instant deadline = Instant.parse("2026-12-08T10:00:00Z");
    return switch (state) {
      case RESERVING_STOCK -> reserving(deadline);
      case CAPTURING_PAYMENT -> capturing(deadline);
      case ISSUING_INVOICE -> issuing(deadline);
      case REFUNDING_PAYMENT -> refunding(deadline, 1);
      case RELEASING_STOCK -> releasing(deadline, 1);
      case COMPLETED -> completed();
      case FAILED -> failed(CheckoutFailureReason.PAYMENT_DECLINED);
      case COMPENSATION_STUCK -> throw new IllegalArgumentException("Stuck is covered elsewhere");
    };
  }

  @Test
  @DisplayName("Relanzamientos concurrentes confirman un solo efecto")
  void should_confirm_single_relaunch_when_two_requests_race() throws Exception {
    UUID sagaId = stuckSaga(CompensationStep.REFUND_PAYMENT);
    UUID orderId = orderId(sagaId);
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    var manual = new ThreadLocal<Boolean>();
    blockSecondLoad(orderId, loaded, release, manual);

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<Integer> loser =
          pool.submit(
              () -> {
                manual.set(Boolean.TRUE);
                try {
                  return retryStatus(admin, orderId);
                } finally {
                  manual.remove();
                }
              });
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(retryStatus(admin, orderId)).isEqualTo(202);
      release.countDown();
      assertThat(loser.get(20, TimeUnit.SECONDS)).isEqualTo(409);
    } finally {
      pool.shutdownNow();
    }

    assertThat(progressRows(orderId))
        .extracting(ProgressRow::step)
        .containsExactly("COMPENSATION_RELAUNCHED", "REFUND_STARTED");
    assertThat(sagaState(sagaId)).isEqualTo("REFUNDING_PAYMENT");
  }

  @Test
  @DisplayName("Fallo técnico revierte el relanzamiento completo")
  void should_rollback_relaunch_when_storage_fails() throws Exception {
    UUID sagaId = stuckSaga(CompensationStep.REFUND_PAYMENT);
    UUID orderId = orderId(sagaId);
    String admin = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "ADMIN");
    var before = purchaseSnapshot();
    doThrow(new DataAccessResourceFailureException("test unavailable"))
        .when(spiedCheckoutCommands)
        .enqueue(anyList());

    mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", orderId)
                .header("Authorization", "Bearer " + admin))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/checkout-unavailable"));
    before.assertSame(purchaseSnapshot());
  }

  private void blockSecondLoad(
      UUID orderId, CountDownLatch loaded, CountDownLatch release, ThreadLocal<Boolean> manual) {
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              if (Boolean.TRUE.equals(manual.get())) {
                loaded.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
              return result;
            })
        .when(spiedCheckoutSagas)
        .loadByOrderId(orderId);
  }

  private int retryStatus(String admin, UUID orderId) throws Exception {
    return mvc.perform(
            post("/api/orders/{id}/checkout/compensation-retry", orderId)
                .header("Authorization", "Bearer " + admin))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private UUID stuckSaga(CompensationStep step) {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    var progress =
        new CheckoutProgress(
            CheckoutState.COMPENSATION_STUCK,
            Optional.empty(),
            3,
            CheckoutFailure.compensating(CheckoutFailureReason.PAYMENT_TIMEOUT, step),
            step == CompensationStep.REFUND_PAYMENT);
    return stagedSaga(UUID.randomUUID(), order.id(), progress);
  }
}
