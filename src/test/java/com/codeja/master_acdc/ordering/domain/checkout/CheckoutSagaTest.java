package com.codeja.master_acdc.ordering.domain.checkout;

import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.EUR;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.LINES;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.NOW;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.ORDER_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.PAYMENT_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.POLICY;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RELEASE_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.RESERVATION_TIMEOUT;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.SAGA_ID;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.TOTAL;
import static com.codeja.master_acdc.ordering.domain.checkout.CheckoutSagaFixture.releasing;
import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentCaptured;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentDeclined;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.PaymentRefunded;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockRejected;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockReleased;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply.StockReserved;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CheckoutSagaTest {

  @Test
  @DisplayName("Inicio solicita reservar stock")
  void should_request_stock_reservation_when_checkout_starts() {
    CheckoutSaga saga = CheckoutSaga.place(CheckoutSagaFixture.DATA, POLICY, NOW);

    assertThat(saga.state()).isEqualTo(CheckoutState.RESERVING_STOCK);
    assertThat(saga.deadline()).contains(NOW.plus(RESERVATION_TIMEOUT));
    assertThat(saga.retries()).isZero();
    assertThat(saga.paymentRequested()).isFalse();
    assertThat(saga.reason()).isEmpty();
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.sagaId()).isEqualTo(SAGA_ID);
    assertThat(saga.orderId()).isEqualTo(ORDER_ID);
    assertThat(saga.lines()).containsExactlyElementsOf(LINES);
    assertThat(saga.total()).isEqualTo(TOTAL);
    assertThat(saga.currency()).isEqualTo(EUR);
    assertThat(saga.policy()).isEqualTo(POLICY);
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReserveStock(SAGA_ID, ORDER_ID, LINES));
    assertThat(saga.pullCommands()).isEmpty();
  }

  @Test
  @DisplayName("Stock reservado inicia el cobro")
  void should_start_payment_when_stock_is_reserved() {
    CheckoutSaga saga = CheckoutSagaFixture.placed();
    saga.pullCommands();
    Instant at = NOW.plusSeconds(3);

    saga.on(new StockReserved(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.CAPTURING_PAYMENT);
    assertThat(saga.deadline()).contains(at.plus(PAYMENT_TIMEOUT));
    assertThat(saga.paymentRequested()).isTrue();
    assertThat(saga.retries()).isZero();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.CapturePayment(SAGA_ID, ORDER_ID, TOTAL, EUR));
  }

  @Test
  @DisplayName("Cobro aceptado pasa a esperar la factura")
  void should_wait_for_invoice_when_payment_is_captured() {
    CheckoutSaga saga = capturing();
    saga.pullCommands();
    Instant at = NOW.plusSeconds(4);

    saga.on(new PaymentCaptured(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.ISSUING_INVOICE);
    assertThat(saga.deadline()).contains(at.plus(CheckoutSagaFixture.INVOICE_TIMEOUT));
    assertThat(saga.reason()).isEmpty();
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(
            new CheckoutCommand.ConfirmOrder(SAGA_ID, ORDER_ID),
            new CheckoutCommand.IssueInvoice(SAGA_ID, ORDER_ID, TOTAL, EUR));
  }

  @Test
  @DisplayName("Stock insuficiente")
  void should_reject_order_when_stock_is_insufficient() {
    assertReservationRejected(CheckoutFailureReason.INSUFFICIENT_STOCK);
  }

  @Test
  @DisplayName("Producto desconocido en la reserva")
  void should_reject_order_when_product_is_unknown() {
    assertReservationRejected(CheckoutFailureReason.UNKNOWN_PRODUCT);
  }

  private static void assertReservationRejected(CheckoutFailureReason reason) {
    CheckoutSaga saga = CheckoutSagaFixture.placed();
    saga.pullCommands();

    saga.on(new StockRejected(SAGA_ID, reason), NOW.plusSeconds(1));

    assertThat(saga.state()).isEqualTo(CheckoutState.FAILED);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.reason()).contains(reason);
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RejectOrder(SAGA_ID, ORDER_ID, reason));
  }

  @Test
  @DisplayName("Pago rechazado")
  void should_release_stock_when_payment_is_declined() {
    CheckoutSaga saga = capturing();
    saga.pullCommands();
    Instant at = NOW.plusSeconds(5);

    saga.on(new PaymentDeclined(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_DECLINED);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.retries()).isZero();
    assertThat(saga.paymentRequested()).isTrue();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Timeout de inventario")
  void should_release_stock_when_reservation_times_out() {
    CheckoutSaga saga = CheckoutSagaFixture.placed();
    saga.pullCommands();
    Instant at = NOW.plus(RESERVATION_TIMEOUT);

    saga.on(new CheckoutTimeout(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.INVENTORY_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.paymentRequested()).isFalse();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Timeout de pagos con cobro realizado")
  void should_refund_payment_when_payment_times_out() {
    CheckoutSaga saga = capturing();
    saga.pullCommands();
    Instant at = NOW.plus(PAYMENT_TIMEOUT);

    saga.on(new CheckoutTimeout(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.REFUNDING_PAYMENT);
    assertThat(saga.deadline()).contains(at.plus(CheckoutSagaFixture.REFUND_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.REFUND_PAYMENT);
    assertThat(saga.paymentRequested()).isTrue();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RefundPayment(SAGA_ID, ORDER_ID));
  }

  @Test
  @DisplayName("Cobro anulado permite liberar stock")
  void should_release_stock_when_refund_is_confirmed() {
    CheckoutSaga saga = CheckoutSagaFixture.refunding(2);
    saga.pullCommands();
    Instant at = NOW.plusSeconds(40);

    saga.on(new PaymentRefunded(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.RELEASING_STOCK);
    assertThat(saga.deadline()).contains(at.plus(RELEASE_TIMEOUT));
    assertThat(saga.reason()).contains(CheckoutFailureReason.PAYMENT_TIMEOUT);
    assertThat(saga.compensationStep()).contains(CompensationStep.RELEASE_STOCK);
    assertThat(saga.retries()).isZero();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.ReleaseStock(SAGA_ID, ORDER_ID));
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutFailureReason.class,
      names = {"PAYMENT_DECLINED", "INVENTORY_TIMEOUT", "PAYMENT_TIMEOUT"})
  @DisplayName("Stock liberado termina el rechazo")
  void should_reject_order_when_stock_release_is_confirmed(CheckoutFailureReason reason) {
    boolean paymentRequested = reason != CheckoutFailureReason.INVENTORY_TIMEOUT;
    CheckoutSaga saga = releasing(reason, paymentRequested, 0);
    saga.pullCommands();
    Instant at = NOW.plusSeconds(50);

    saga.on(new StockReleased(SAGA_ID), at);

    assertThat(saga.state()).isEqualTo(CheckoutState.FAILED);
    assertThat(saga.deadline()).isEmpty();
    assertThat(saga.reason()).contains(reason);
    assertThat(saga.compensationStep()).isEmpty();
    assertThat(saga.pullCommands())
        .containsExactly(new CheckoutCommand.RejectOrder(SAGA_ID, ORDER_ID, reason));
  }

  private static CheckoutSaga capturing() {
    CheckoutSaga saga = CheckoutSagaFixture.placed();
    saga.pullCommands();
    saga.on(new StockReserved(SAGA_ID), NOW);
    return saga;
  }
}
