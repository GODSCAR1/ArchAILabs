package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutTimeout;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.ReportCheckoutCompensationStuck;
import com.codeja.master_acdc.ordering.domain.port.ReportInvoiceRetryWarning;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class CheckoutCommandProcessorTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID PRODUCT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final Instant NOW = com.codeja.master_acdc.ordering.OrderFixtures.NOW;
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  private final OrderRepository orders = mock(OrderRepository.class);
  private final PublishOrderEvents events = mock(PublishOrderEvents.class);
  private final EnqueueCheckoutCommands commands = mock(EnqueueCheckoutCommands.class);
  private final ReportCheckoutCompensationStuck alerts =
      mock(ReportCheckoutCompensationStuck.class);
  private final ReportInvoiceRetryWarning invoiceWarnings = mock(ReportInvoiceRetryWarning.class);
  private final CheckoutCommandProcessor processor =
      new CheckoutCommandProcessor(orders, events, commands, alerts, invoiceWarnings);

  @Test
  @DisplayName("Confirmación orquestada conserva origen e importe")
  void should_confirm_order_with_saga_total_when_command_is_confirm_order() {
    Order order = givenOrder(OrderStatus.PENDING);

    processor.apply(placed(), List.of(new CheckoutCommand.ConfirmOrder(SAGA, ORDER)), NOW);

    assertThat(order.status()).isEqualTo(OrderStatus.PAID);
    assertThat(order.version()).isEqualTo(2);
    verify(orders).confirmCheckoutIfPending(ORDER, 2);
    verify(events)
        .publish(
            List.of(
                new OrderConfirmed(
                    ORDER,
                    List.of(new OrderLine(PRODUCT, 2)),
                    2,
                    NOW,
                    new OrderConfirmation(new BigDecimal("25.30"), OrderStatus.PENDING))));
    verifyNoInteractions(commands, alerts);
  }

  @Test
  @DisplayName("Rechazo local conserva motivo y líneas")
  void should_reject_order_with_reason_when_command_is_reject_order() {
    Order order = givenOrder(OrderStatus.PENDING);

    processor.apply(
        placed(),
        List.of(
            new CheckoutCommand.RejectOrder(SAGA, ORDER, CheckoutFailureReason.INSUFFICIENT_STOCK)),
        NOW);

    assertThat(order.status()).isEqualTo(OrderStatus.REJECTED);
    verify(orders).rejectIfPending(ORDER, 2);
    verify(events)
        .publish(
            List.of(
                new OrderRejected(
                    ORDER,
                    List.of(new OrderLine(PRODUCT, 2)),
                    2,
                    NOW,
                    new OrderRejection(SAGA, CheckoutFailureReason.INSUFFICIENT_STOCK))));
    verifyNoInteractions(commands, alerts);
  }

  @Test
  @DisplayName("Comandos remotos se encolan en orden")
  void should_enqueue_remote_commands_when_they_are_remote() {
    List<CheckoutCommand> remote =
        List.of(
            new CheckoutCommand.ReserveStock(SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2))),
            new CheckoutCommand.CapturePayment(SAGA, ORDER, new BigDecimal("25.30"), EUR),
            new CheckoutCommand.RefundPayment(SAGA, ORDER),
            new CheckoutCommand.ReleaseStock(SAGA, ORDER));

    processor.apply(placed(), remote, NOW);

    verify(commands).enqueue(remote);
    verifyNoInteractions(orders, events, alerts, invoiceWarnings);
  }

  @Test
  @DisplayName("Atasco confirmado genera diagnóstico estructurado")
  void should_report_stuck_compensation_when_command_asks_for_alert() {
    CheckoutSaga stuck = stuck();

    processor.apply(
        stuck,
        List.of(new CheckoutCommand.AlertCompensationStuck(SAGA, CompensationStep.RELEASE_STOCK)),
        NOW);

    verify(alerts).report(new CompensationStuck(SAGA, ORDER, CompensationStep.RELEASE_STOCK, 3));
    verifyNoInteractions(orders, events, commands, invoiceWarnings);
  }

  @Test
  void should_do_nothing_when_there_are_no_commands() {
    processor.apply(placed(), List.of(), NOW);

    verifyNoInteractions(orders, events, commands, alerts, invoiceWarnings);
  }

  @Test
  void should_propagate_conflict_without_publishing_when_conditional_write_loses() {
    givenOrder(OrderStatus.PENDING);
    doThrow(new ObjectOptimisticLockingFailureException(Order.class, ORDER))
        .when(orders)
        .confirmCheckoutIfPending(ORDER, 2);

    assertThatThrownBy(
            () ->
                processor.apply(
                    placed(), List.of(new CheckoutCommand.ConfirmOrder(SAGA, ORDER)), NOW))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    verify(events, never()).publish(any());
  }

  private Order givenOrder(OrderStatus status) {
    Order order =
        Order.restore(ORDER, UUID.randomUUID(), status, List.of(new OrderLine(PRODUCT, 2)), 1);
    when(orders.findVisibleById(ORDER, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.of(order));
    return order;
  }

  private static CheckoutSaga placed() {
    return CheckoutSaga.place(
        new CheckoutData(
            SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2)), new BigDecimal("25.30"), EUR),
        POLICY,
        NOW);
  }

  private static CheckoutSaga stuck() {
    CheckoutSaga saga = placed();
    saga.on(new CheckoutReply.StockReserved(SAGA), NOW);
    saga.on(new CheckoutReply.PaymentDeclined(SAGA), NOW);
    for (int attempt = 0; attempt < 4; attempt++) {
      Instant deadline = saga.deadline().orElseThrow();
      saga.on(new CheckoutTimeout(SAGA), deadline.plusSeconds(1));
    }
    return saga;
  }
}
