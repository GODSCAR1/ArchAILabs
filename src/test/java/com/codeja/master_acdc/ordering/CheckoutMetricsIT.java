package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.doReturn;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutMetricsIT extends CheckoutSupport {
  private static final Instant CREATED = Instant.parse("2026-12-01T10:00:00Z");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  @Autowired private io.micrometer.core.instrument.MeterRegistry registry;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Duración sobrevive a la reconstrucción de la SAGA")
  void should_measure_duration_when_saga_is_reloaded_and_completed() {
    UUID sagaId = UUID.randomUUID();
    Order order = pendingOrder(List.of(new OrderLine(UUID.randomUUID(), 1)));
    spiedCheckoutSagas.save(issuing(sagaId, order.id()), 0);
    setCreatedAt(sagaId, CREATED);
    Timer timer = timer();
    long beforeCount = timer.count();
    double beforeSeconds = timer.totalTime(TimeUnit.SECONDS);
    doReturn(CREATED.plusSeconds(90)).when(spiedClock).instant();

    handleReply.handle(new CheckoutReply.InvoiceIssued(sagaId));

    assertThat(timer.count()).isEqualTo(beforeCount + 1);
    assertThat(timer.totalTime(TimeUnit.SECONDS)).isCloseTo(beforeSeconds + 90, within(0.001));
  }

  @Test
  @DisplayName("Estados no terminales y duplicados no añaden duración")
  void should_not_add_duration_when_state_is_intermediate_or_duplicated() {
    UUID sagaId = UUID.randomUUID();
    Order order = pendingOrder(List.of(new OrderLine(UUID.randomUUID(), 1)));
    spiedCheckoutSagas.save(capturing(sagaId, order.id()), 0);
    setCreatedAt(sagaId, CREATED);
    Timer timer = timer();
    long beforeCount = timer.count();
    doReturn(CREATED.plusSeconds(90)).when(spiedClock).instant();

    handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId));
    assertThat(timer.count()).isEqualTo(beforeCount);

    handleReply.handle(new CheckoutReply.InvoiceIssued(sagaId));
    assertThat(timer.count()).isEqualTo(beforeCount + 1);

    handleReply.handle(new CheckoutReply.InvoiceIssued(sagaId));
    assertThat(timer.count()).isEqualTo(beforeCount + 1);
  }

  @Test
  @DisplayName("Rollback no publica una medición")
  void should_not_publish_measurement_when_transaction_rolls_back() {
    UUID sagaId = UUID.randomUUID();
    Order order = pendingOrder(List.of(new OrderLine(UUID.randomUUID(), 1)));
    spiedCheckoutSagas.save(capturing(sagaId, order.id()), 0);
    setCreatedAt(sagaId, CREATED);
    double paid = paidCount();
    Timer timer = timer();
    long durations = timer.count();

    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId));
              status.setRollbackOnly();
            });

    assertThat(paidCount()).isEqualTo(paid);
    assertThat(timer.count()).isEqualTo(durations);
    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");
  }

  private CheckoutSaga capturing(UUID sagaId, UUID orderId) {
    CheckoutSaga saga = placed(sagaId, orderId);
    saga.on(new CheckoutReply.StockReserved(sagaId), CREATED);
    saga.pullCommands();
    return saga;
  }

  private CheckoutSaga issuing(UUID sagaId, UUID orderId) {
    CheckoutSaga saga = capturing(sagaId, orderId);
    saga.on(new CheckoutReply.PaymentCaptured(sagaId), CREATED);
    saga.pullCommands();
    saga.pullEvents();
    return saga;
  }

  private static CheckoutSaga placed(UUID sagaId, UUID orderId) {
    return CheckoutSaga.place(
        new CheckoutData(
            sagaId,
            orderId,
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            new BigDecimal("10.00"),
            EUR),
        POLICY,
        CREATED);
  }

  private void setCreatedAt(UUID sagaId, Instant createdAt) {
    jdbc.update(
        "update checkout_saga set created_at = ? where id = ?", Timestamp.from(createdAt), sagaId);
  }

  private Timer timer() {
    return registry.get("shop.checkout.duration").timer();
  }

  private double paidCount() {
    return registry.get("shop.orders.paid").counter().count();
  }
}
