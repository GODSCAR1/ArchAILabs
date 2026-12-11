package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.event.CheckoutEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.exception.CheckoutCorrelationException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Coordinador del checkout: reserva, cobra, confirma o compensa en orden inverso.
 *
 * <p>No modifica pedidos ni stock: emite comandos locales que la integración aplica de forma
 * atómica.
 */
public final class CheckoutSaga {
  static final int MAX_RETRIES = 3;

  private final CheckoutData data;
  private final CheckoutPolicy policy;
  private final List<CheckoutCommand> commands = new ArrayList<>();
  private final List<CheckoutEvent> events = new ArrayList<>();
  private CheckoutProgress progress;

  private CheckoutSaga(CheckoutData data, CheckoutPolicy policy, CheckoutProgress progress) {
    this.data = data;
    this.policy = policy;
    this.progress = progress;
  }

  /** Arranca una compra en RESERVING_STOCK y solicita una única reserva. */
  public static CheckoutSaga place(
      @Nullable CheckoutData data, @Nullable CheckoutPolicy policy, @Nullable Instant now) {
    if (data == null || policy == null || now == null) {
      throw new InvalidCheckoutException("checkout start data is required");
    }
    CheckoutSaga saga =
        new CheckoutSaga(
            data,
            policy,
            new CheckoutProgress(
                CheckoutState.RESERVING_STOCK,
                Optional.of(now.plus(policy.reservationTimeout())),
                0,
                CheckoutFailure.none(),
                false));
    saga.emit(new CheckoutCommand.ReserveStock(data.sagaId(), data.orderId(), data.lines()));
    saga.recordStep(CheckoutStep.CHECKOUT_STARTED, now);
    return saga;
  }

  /** Reconstruye el coordinador desde su estado, sin comandos pendientes. */
  public static CheckoutSaga restore(@Nullable CheckoutSnapshot snapshot) {
    if (snapshot == null
        || snapshot.data() == null
        || snapshot.policy() == null
        || snapshot.progress() == null) {
      throw new InvalidCheckoutException("checkout snapshot is required");
    }
    CheckoutSaga saga = new CheckoutSaga(snapshot.data(), snapshot.policy(), snapshot.progress());
    CheckoutCoherence.validate(snapshot.progress());
    return saga;
  }

  public UUID sagaId() {
    return data.sagaId();
  }

  public UUID orderId() {
    return data.orderId();
  }

  public List<OrderLine> lines() {
    return data.lines();
  }

  public BigDecimal total() {
    return data.total();
  }

  public Currency currency() {
    return data.currency();
  }

  public CheckoutPolicy policy() {
    return policy;
  }

  public CheckoutState state() {
    return progress.state();
  }

  public Optional<Instant> deadline() {
    return progress.deadline();
  }

  public int retries() {
    return progress.retries();
  }

  public Optional<CheckoutFailureReason> reason() {
    return progress.failure().reason();
  }

  public Optional<CompensationStep> compensationStep() {
    return progress.failure().step();
  }

  public boolean paymentRequested() {
    return progress.paymentRequested();
  }

  public CheckoutSnapshot snapshot() {
    return new CheckoutSnapshot(data, policy, progress);
  }

  /** Entrega los comandos pendientes en orden y vacía la cola. */
  public List<CheckoutCommand> pullCommands() {
    List<CheckoutCommand> pending = List.copyOf(commands);
    commands.clear();
    return pending;
  }

  /** Entrega los hechos aceptados en orden y vacía la cola, sin afectar los comandos. */
  public List<CheckoutEvent> pullEvents() {
    List<CheckoutEvent> pending = List.copyOf(events);
    events.clear();
    return pending;
  }

  /** Reserva aceptada: pasa a cobrar. */
  public void on(CheckoutReply.StockReserved reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() != CheckoutState.RESERVING_STOCK) {
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.CAPTURING_PAYMENT,
            Optional.of(now.plus(policy.paymentTimeout())),
            0,
            CheckoutFailure.none(),
            true);
    emit(new CheckoutCommand.CapturePayment(sagaId(), orderId(), total(), currency()));
    recordStep(CheckoutStep.STOCK_RESERVED, now);
  }

  /** Reserva rechazada: falla y rechaza el pedido sin cobrar ni liberar. */
  public void on(CheckoutReply.StockRejected reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() != CheckoutState.RESERVING_STOCK) {
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.FAILED,
            Optional.empty(),
            0,
            CheckoutFailure.failed(reply.reason()),
            progress.paymentRequested());
    emit(new CheckoutCommand.RejectOrder(sagaId(), orderId(), reply.reason()));
    recordStep(CheckoutStep.STOCK_REJECTED, now);
  }

  /** Cobro aceptado: confirma, solicita la factura y espera; un cobro tardío anula. */
  public void on(CheckoutReply.PaymentCaptured reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() == CheckoutState.CAPTURING_PAYMENT) {
      progress =
          new CheckoutProgress(
              CheckoutState.ISSUING_INVOICE,
              Optional.of(now.plus(policy.invoiceTimeout())),
              0,
              CheckoutFailure.none(),
              true);
      emit(new CheckoutCommand.ConfirmOrder(sagaId(), orderId()));
      emit(new CheckoutCommand.IssueInvoice(sagaId(), orderId(), total(), currency()));
      recordStep(CheckoutStep.PAYMENT_CAPTURED, now);
      recordStep(CheckoutStep.INVOICE_REQUESTED, now);
      return;
    }
    if (reiteratesRefund()) {
      emit(new CheckoutCommand.RefundPayment(sagaId(), orderId()));
    }
  }

  /** Factura emitida: completa la compra sin tocar pedido, stock ni dinero. */
  public void on(CheckoutReply.InvoiceIssued reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() != CheckoutState.ISSUING_INVOICE) {
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.COMPLETED,
            Optional.empty(),
            progress.retries(),
            CheckoutFailure.none(),
            true);
    recordStep(CheckoutStep.INVOICE_ISSUED, now);
  }

  /** Pago rechazado: libera la reserva sin devolución. */
  public void on(CheckoutReply.PaymentDeclined reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() != CheckoutState.CAPTURING_PAYMENT) {
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.RELEASING_STOCK,
            Optional.of(now.plus(policy.releaseTimeout())),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_DECLINED, CompensationStep.RELEASE_STOCK),
            progress.paymentRequested());
    emit(new CheckoutCommand.ReleaseStock(sagaId(), orderId()));
    recordStep(CheckoutStep.PAYMENT_DECLINED, now);
    recordStep(CheckoutStep.RELEASE_STARTED, now);
  }

  /** Pago no cobrado por indisponibilidad: libera la reserva sin devolución. */
  public void on(CheckoutReply.PaymentUnavailable reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (progress.state() != CheckoutState.CAPTURING_PAYMENT) {
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.RELEASING_STOCK,
            Optional.of(now.plus(policy.releaseTimeout())),
            0,
            CheckoutFailure.compensating(reply.reason(), CompensationStep.RELEASE_STOCK),
            progress.paymentRequested());
    emit(new CheckoutCommand.ReleaseStock(sagaId(), orderId()));
    recordStep(CheckoutStep.RELEASE_STARTED, now);
  }

  /** Anulación confirmada: libera la reserva conservando el motivo original. */
  public void on(CheckoutReply.PaymentRefunded reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (!confirmsCurrentRefund()) {
      return;
    }
    CheckoutFailureReason reason = progress.failure().reason().orElseThrow();
    progress =
        new CheckoutProgress(
            CheckoutState.RELEASING_STOCK,
            Optional.of(now.plus(policy.releaseTimeout())),
            0,
            CheckoutFailure.compensating(reason, CompensationStep.RELEASE_STOCK),
            progress.paymentRequested());
    emit(new CheckoutCommand.ReleaseStock(sagaId(), orderId()));
    recordStep(CheckoutStep.PAYMENT_REFUNDED, now);
    recordStep(CheckoutStep.RELEASE_STARTED, now);
  }

  /** Liberación confirmada: rechaza el pedido con el motivo conservado. */
  public void on(CheckoutReply.StockReleased reply, Instant now) {
    requireCorrelation(reply.sagaId());
    if (!confirmsCurrentRelease()) {
      return;
    }
    CheckoutFailureReason reason = progress.failure().reason().orElseThrow();
    progress =
        new CheckoutProgress(
            CheckoutState.FAILED,
            Optional.empty(),
            0,
            CheckoutFailure.failed(reason),
            progress.paymentRequested());
    emit(new CheckoutCommand.RejectOrder(sagaId(), orderId(), reason));
    recordStep(CheckoutStep.STOCK_RELEASED, now);
  }

  /** Vencimiento determinista: solo actúa desde el plazo, con el instante recibido. */
  public void on(CheckoutTimeout timeout, Instant now) {
    requireCorrelation(timeout.sagaId());
    Optional<Instant> deadline = progress.deadline();
    if (deadline.isEmpty() || now.isBefore(deadline.orElseThrow())) {
      return;
    }
    switch (progress.state()) {
      case RESERVING_STOCK -> startReleaseForInventoryTimeout(now);
      case CAPTURING_PAYMENT -> startRefundForPaymentTimeout(now);
      case ISSUING_INVOICE -> retryInvoice(now);
      case REFUNDING_PAYMENT ->
          retryCompensation(CompensationStep.REFUND_PAYMENT, policy.refundTimeout(), now);
      case RELEASING_STOCK ->
          retryCompensation(CompensationStep.RELEASE_STOCK, policy.releaseTimeout(), now);
      default -> {
        // COMPLETED, FAILED y COMPENSATION_STUCK no tienen plazo o no se reintentan.
      }
    }
  }

  /** Relanzamiento administrativo: reactiva únicamente el paso atascado. */
  public void on(RetryCompensation retry, Instant now) {
    requireCorrelation(retry.sagaId());
    if (progress.state() != CheckoutState.COMPENSATION_STUCK) {
      return;
    }
    CompensationStep step = progress.failure().step().orElseThrow();
    CheckoutCommand command =
        switch (step) {
          case REFUND_PAYMENT -> retryRefundFromStuck(now);
          case RELEASE_STOCK -> retryReleaseFromStuck(now);
        };
    emit(command);
    recordStep(CheckoutStep.COMPENSATION_RELAUNCHED, now);
    recordStep(
        switch (step) {
          case REFUND_PAYMENT -> CheckoutStep.REFUND_STARTED;
          case RELEASE_STOCK -> CheckoutStep.RELEASE_STARTED;
        },
        now);
  }

  private void startReleaseForInventoryTimeout(Instant now) {
    progress =
        new CheckoutProgress(
            CheckoutState.RELEASING_STOCK,
            Optional.of(now.plus(policy.releaseTimeout())),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.INVENTORY_TIMEOUT, CompensationStep.RELEASE_STOCK),
            progress.paymentRequested());
    emit(new CheckoutCommand.ReleaseStock(sagaId(), orderId()));
    recordStep(CheckoutStep.INVENTORY_TIMEOUT, now);
    recordStep(CheckoutStep.RELEASE_STARTED, now);
  }

  private void startRefundForPaymentTimeout(Instant now) {
    progress =
        new CheckoutProgress(
            CheckoutState.REFUNDING_PAYMENT,
            Optional.of(now.plus(policy.refundTimeout())),
            0,
            CheckoutFailure.compensating(
                CheckoutFailureReason.PAYMENT_TIMEOUT, CompensationStep.REFUND_PAYMENT),
            true);
    emit(new CheckoutCommand.RefundPayment(sagaId(), orderId()));
    recordStep(CheckoutStep.PAYMENT_TIMEOUT, now);
    recordStep(CheckoutStep.REFUND_STARTED, now);
  }

  private void retryInvoice(Instant now) {
    int retries =
        progress.retries() == Integer.MAX_VALUE ? Integer.MAX_VALUE : progress.retries() + 1;
    progress =
        new CheckoutProgress(
            CheckoutState.ISSUING_INVOICE,
            Optional.of(now.plus(policy.invoiceTimeout())),
            retries,
            CheckoutFailure.none(),
            true);
    emit(new CheckoutCommand.IssueInvoice(sagaId(), orderId(), total(), currency()));
    if (retries == MAX_RETRIES) {
      emit(new CheckoutCommand.WarnInvoiceRetry(sagaId(), orderId()));
      recordStep(CheckoutStep.INVOICE_RETRY_WARNING, now);
    }
  }

  private void retryCompensation(CompensationStep step, Duration timeout, Instant now) {
    if (progress.retries() < MAX_RETRIES) {
      progress =
          new CheckoutProgress(
              progress.state(),
              Optional.of(now.plus(timeout)),
              progress.retries() + 1,
              progress.failure(),
              progress.paymentRequested());
      emit(compensationCommand(step));
      recordStep(CheckoutStep.COMPENSATION_RETRIED, now);
      return;
    }
    progress =
        new CheckoutProgress(
            CheckoutState.COMPENSATION_STUCK,
            Optional.empty(),
            progress.retries(),
            progress.failure(),
            progress.paymentRequested());
    emit(new CheckoutCommand.AlertCompensationStuck(sagaId(), step));
    recordStep(CheckoutStep.COMPENSATION_STUCK, now);
  }

  private CheckoutCommand retryRefundFromStuck(Instant now) {
    CheckoutFailureReason reason = progress.failure().reason().orElseThrow();
    progress =
        new CheckoutProgress(
            CheckoutState.REFUNDING_PAYMENT,
            Optional.of(now.plus(policy.refundTimeout())),
            0,
            CheckoutFailure.compensating(reason, CompensationStep.REFUND_PAYMENT),
            progress.paymentRequested());
    return new CheckoutCommand.RefundPayment(sagaId(), orderId());
  }

  private CheckoutCommand retryReleaseFromStuck(Instant now) {
    CheckoutFailureReason reason = progress.failure().reason().orElseThrow();
    progress =
        new CheckoutProgress(
            CheckoutState.RELEASING_STOCK,
            Optional.of(now.plus(policy.releaseTimeout())),
            0,
            CheckoutFailure.compensating(reason, CompensationStep.RELEASE_STOCK),
            progress.paymentRequested());
    return new CheckoutCommand.ReleaseStock(sagaId(), orderId());
  }

  private CheckoutCommand compensationCommand(CompensationStep step) {
    return switch (step) {
      case REFUND_PAYMENT -> new CheckoutCommand.RefundPayment(sagaId(), orderId());
      case RELEASE_STOCK -> new CheckoutCommand.ReleaseStock(sagaId(), orderId());
    };
  }

  private boolean reiteratesRefund() {
    CheckoutState state = progress.state();
    return progress.paymentRequested()
        && (state == CheckoutState.RELEASING_STOCK
            || state == CheckoutState.FAILED
            || state == CheckoutState.COMPENSATION_STUCK);
  }

  private boolean confirmsCurrentRefund() {
    return switch (progress.state()) {
      case REFUNDING_PAYMENT -> true;
      case COMPENSATION_STUCK ->
          progress.failure().step().equals(Optional.of(CompensationStep.REFUND_PAYMENT));
      case RESERVING_STOCK,
          CAPTURING_PAYMENT,
          ISSUING_INVOICE,
          RELEASING_STOCK,
          COMPLETED,
          FAILED ->
          false;
    };
  }

  private boolean confirmsCurrentRelease() {
    return switch (progress.state()) {
      case RELEASING_STOCK -> true;
      case COMPENSATION_STUCK ->
          progress.failure().step().equals(Optional.of(CompensationStep.RELEASE_STOCK));
      case RESERVING_STOCK,
          CAPTURING_PAYMENT,
          ISSUING_INVOICE,
          REFUNDING_PAYMENT,
          COMPLETED,
          FAILED ->
          false;
    };
  }

  private void requireCorrelation(UUID incoming) {
    if (!data.sagaId().equals(incoming)) {
      throw new CheckoutCorrelationException(data.sagaId(), incoming);
    }
  }

  private void emit(CheckoutCommand command) {
    commands.add(command);
  }

  private void recordStep(CheckoutStep step, Instant now) {
    events.add(new OrderCheckoutProgressed(sagaId(), orderId(), step, progress, now));
  }
}
