package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PaymentCheckoutConcurrencyIT extends PaymentCheckoutITSupport {
  @Autowired private CapturePaymentUseCase capture;
  @Autowired private RefundPaymentUseCase refund;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Capturas y anulaciones concurrentes conservan el neto")
  void should_keep_net_zero_when_capture_and_refund_race() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      Future<PaymentDetail> captured =
          executor.submit(
              () -> {
                start.await();
                return capture.capture(
                    new CapturePaymentCommand(saga, order, new BigDecimal("10.00"), "EUR"));
              });
      Future<PaymentDetail> refunded =
          executor.submit(
              () -> {
                start.await();
                return refund.refund(new RefundPaymentCommand(saga, order));
              });
      start.countDown();
      captured.get(30, TimeUnit.SECONDS);
      refunded.get(30, TimeUnit.SECONDS);
    }

    assertThat(status(saga)).isEqualTo("REFUNDED");
    assertThat(movements(saga, "CAPTURE")).isLessThanOrEqualTo(1);
    assertThat(movements(saga, "REFUND")).isLessThanOrEqualTo(1);
    assertThat(net(saga)).isEqualByComparingTo("0.00");
  }

  @Test
  @DisplayName("Anulaciones concurrentes de un cobro dejan una sola anulación")
  void should_keep_one_refund_when_refunds_race_on_existing_row() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    capture.capture(new CapturePaymentCommand(saga, order, new BigDecimal("10.00"), "EUR"));
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      Future<PaymentDetail> first =
          executor.submit(
              () -> {
                start.await();
                return refund.refund(new RefundPaymentCommand(saga, order));
              });
      Future<PaymentDetail> second =
          executor.submit(
              () -> {
                start.await();
                return refund.refund(new RefundPaymentCommand(saga, order));
              });
      start.countDown();
      first.get(30, TimeUnit.SECONDS);
      second.get(30, TimeUnit.SECONDS);
    }

    assertThat(status(saga)).isEqualTo("REFUNDED");
    assertThat(movements(saga, "CAPTURE")).isEqualTo(1);
    assertThat(movements(saga, "REFUND")).isEqualTo(1);
    assertThat(net(saga)).isEqualByComparingTo("0.00");
  }

  @Test
  @DisplayName("El bloqueo de una saga concurrente tiene timeout observable")
  void should_timeout_when_another_command_holds_the_payment_lock() throws Exception {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    capture.capture(new CapturePaymentCommand(saga, order, new BigDecimal("10.00"), "EUR"));
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try (var executor = Executors.newSingleThreadExecutor()) {
      Future<?> holder =
          executor.submit(
              () -> {
                TransactionTemplate transactions = new TransactionTemplate(manager);
                transactions.executeWithoutResult(
                    status -> {
                      jdbc.queryForObject(
                          "select id from payments.checkout_payment where id = ? for update",
                          UUID.class,
                          saga);
                      locked.countDown();
                      try {
                        release.await(10, TimeUnit.SECONDS);
                      } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("lock holder interrupted", interrupted);
                      }
                    });
              });
      locked.await(10, TimeUnit.SECONDS);

      assertThatThrownBy(
              () ->
                  capture.capture(
                      new CapturePaymentCommand(saga, order, new BigDecimal("10.00"), "EUR")))
          .isInstanceOf(DataAccessException.class);
      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    }
  }
}
