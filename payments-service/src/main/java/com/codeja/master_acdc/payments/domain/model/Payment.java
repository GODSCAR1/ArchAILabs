package com.codeja.master_acdc.payments.domain.model;

import com.codeja.master_acdc.payments.domain.event.PaymentCaptured;
import com.codeja.master_acdc.payments.domain.event.PaymentDeclined;
import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.event.PaymentRefunded;
import com.codeja.master_acdc.payments.domain.event.PaymentUnavailable;
import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Pago durable de una saga de checkout: su identidad es el sagaId. */
public final class Payment {
  public static final BigDecimal MAX_TOTAL = CheckoutAmount.MAX_TOTAL;
  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

  private final UUID id;
  private final UUID orderId;
  private @Nullable BigDecimal total;
  private @Nullable String currency;
  private PaymentStatus status;
  private @Nullable PaymentUnavailableReason reason;
  private boolean cancelledBeforeCapture;
  private boolean charged;
  private final List<PaymentEvent> events = new ArrayList<>();

  private Payment(PaymentSnapshot snapshot) {
    this.id = Objects.requireNonNull(snapshot.sagaId(), "sagaId is required");
    this.orderId = Objects.requireNonNull(snapshot.orderId(), "orderId is required");
    validateAmount(snapshot.total(), snapshot.currency());
    validateReason(snapshot.status(), snapshot.reason());
    this.total = snapshot.total();
    this.currency = snapshot.currency();
    this.status = Objects.requireNonNull(snapshot.status(), "status is required");
    this.reason = snapshot.reason();
    this.cancelledBeforeCapture = snapshot.cancelledBeforeCapture();
    this.charged = snapshot.charged();
  }

  /** Crea el candidato idempotente de la saga; un importe ausente es válido para una anulación. */
  public static Payment place(
      UUID sagaId, UUID orderId, @Nullable BigDecimal total, @Nullable String currency) {
    return new Payment(
        new PaymentSnapshot(
            sagaId, orderId, total, currency, PaymentStatus.PENDING, null, false, false));
  }

  /** Reconstruye el pago desde persistencia. */
  public static Payment restore(PaymentSnapshot snapshot) {
    return new Payment(snapshot);
  }

  public UUID id() {
    return id;
  }

  public UUID orderId() {
    return orderId;
  }

  public PaymentStatus status() {
    return status;
  }

  public Optional<BigDecimal> total() {
    return Optional.ofNullable(total);
  }

  public Optional<String> currency() {
    return Optional.ofNullable(currency);
  }

  public Optional<PaymentUnavailableReason> unavailableReason() {
    return Optional.ofNullable(reason);
  }

  public boolean cancelledBeforeCapture() {
    return cancelledBeforeCapture;
  }

  public boolean charged() {
    return charged;
  }

  /**
   * Fija o comprueba el importe de la captura; un pago ya anulado solo lo conserva como referencia.
   */
  public void fixCaptureAmount(
      UUID requestedOrderId, BigDecimal requestedTotal, String requestedCurrency) {
    validateOrder(requestedOrderId);
    validateAmount(requestedTotal, requestedCurrency);
    if (total == null) {
      total = requestedTotal;
      currency = requestedCurrency;
      return;
    }
    if (total.compareTo(requestedTotal) != 0 || !currency.equals(requestedCurrency)) {
      throw new PaymentConflictException(id, "total or currency differs from the stored payment");
    }
  }

  public void validateOrder(UUID requestedOrderId) {
    if (!orderId.equals(requestedOrderId)) {
      throw new PaymentConflictException(id, "orderId differs from the stored payment");
    }
  }

  /** Fija el pago en captura en curso antes de salir a la pasarela; un reenvío la retoma. */
  public boolean startCapture() {
    if (status == PaymentStatus.PENDING) {
      status = PaymentStatus.CAPTURING;
    }
    return status == PaymentStatus.CAPTURING;
  }

  public boolean needsGatewayCapture() {
    return status == PaymentStatus.PENDING || status == PaymentStatus.CAPTURING;
  }

  public void recordCapture(CaptureOutcome outcome, Instant occurredAt) {
    if (status != PaymentStatus.PENDING && status != PaymentStatus.CAPTURING) {
      throw new InvalidPaymentException("capture outcome requires a pending or capturing payment");
    }
    Transition transition =
        switch (outcome) {
          case APPROVED ->
              new Transition(
                  PaymentStatus.CAPTURED, true, null, new PaymentCaptured(id, occurredAt));
          case DECLINED ->
              new Transition(
                  PaymentStatus.DECLINED, false, null, new PaymentDeclined(id, occurredAt));
          case NO_RESPONSE -> new Transition(PaymentStatus.CAPTURE_UNCERTAIN, false, null, null);
          case CAPTURED_NO_RESPONSE ->
              new Transition(PaymentStatus.CAPTURE_UNCERTAIN, true, null, null);
          case GATEWAY_UNAVAILABLE ->
              unavailable(PaymentUnavailableReason.PAYMENT_GATEWAY_UNAVAILABLE, occurredAt);
          case CAPACITY_EXCEEDED ->
              unavailable(PaymentUnavailableReason.PAYMENT_CAPACITY_EXCEEDED, occurredAt);
        };
    status = transition.status();
    charged = transition.charged();
    reason = transition.reason();
    if (transition.event() != null) {
      events.add(transition.event());
    }
  }

  /** Repite la respuesta durable de una captura ya resuelta, sin llamar a la pasarela. */
  public void repeatCapture(Instant occurredAt) {
    @Nullable PaymentEvent response =
        switch (status) {
          case CAPTURED -> new PaymentCaptured(id, occurredAt);
          case DECLINED, REFUNDED, REFUNDING -> new PaymentDeclined(id, occurredAt);
          case CAPTURE_UNCERTAIN -> null;
          case UNAVAILABLE -> new PaymentUnavailable(id, reasonOrFail(), occurredAt);
          case PENDING, CAPTURING ->
              throw new InvalidPaymentException("a pending payment needs the gateway");
        };
    if (response != null) {
      events.add(response);
    }
  }

  /** Fija el pago en devolución en curso si hubo un cobro que devolver. */
  public boolean startRefund() {
    if (needsGatewayRefund()) {
      status = PaymentStatus.REFUNDING;
      return true;
    }
    return false;
  }

  /** La anulación solo llama a la pasarela si hubo un cobro que devolver. */
  public boolean needsGatewayRefund() {
    return status == PaymentStatus.CAPTURED
        || status == PaymentStatus.REFUNDING
        || (status == PaymentStatus.CAPTURE_UNCERTAIN && charged);
  }

  /** Anula el pago de forma idempotente y conmutativa; siempre responde. */
  public void refund(UUID requestedOrderId, Instant occurredAt) {
    validateOrder(requestedOrderId);
    if (status == PaymentStatus.REFUNDED) {
      events.add(new PaymentRefunded(id, occurredAt));
      return;
    }
    cancelledBeforeCapture = !charged;
    status = PaymentStatus.REFUNDED;
    reason = null;
    events.add(new PaymentRefunded(id, occurredAt));
  }

  /** Eventos pendientes; solo el agregado los crea y el servicio los publica una vez. */
  public List<PaymentEvent> pullEvents() {
    List<PaymentEvent> pending = List.copyOf(events);
    events.clear();
    return pending;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return this == other || (other instanceof Payment payment && id.equals(payment.id));
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }

  private PaymentUnavailableReason reasonOrFail() {
    @Nullable PaymentUnavailableReason stored = reason;
    if (stored == null) {
      throw new InvalidPaymentException("an unavailable payment requires its reason");
    }
    return stored;
  }

  private Transition unavailable(PaymentUnavailableReason reason, Instant occurredAt) {
    return new Transition(
        PaymentStatus.UNAVAILABLE, false, reason, new PaymentUnavailable(id, reason, occurredAt));
  }

  private static void validateReason(
      PaymentStatus status, @Nullable PaymentUnavailableReason reason) {
    if ((status == PaymentStatus.UNAVAILABLE) != (reason != null)) {
      throw new InvalidPaymentException("the unavailability reason matches its status");
    }
  }

  private static void validateAmount(@Nullable BigDecimal total, @Nullable String currency) {
    if (total == null && currency == null) {
      return;
    }
    if (total == null || currency == null) {
      throw new InvalidPaymentException("total and currency are both required");
    }
    if (total.signum() < 0 || total.compareTo(MAX_TOTAL) > 0) {
      throw new InvalidPaymentException("total is outside the contractual range");
    }
    if (total.remainder(CENT).signum() != 0) {
      throw new InvalidPaymentException("total must be a multiple of 0.01");
    }
    if (!CURRENCY.matcher(currency).matches()) {
      throw new InvalidPaymentException("currency must match ^[A-Z]{3}$");
    }
  }

  private record Transition(
      PaymentStatus status,
      boolean charged,
      @Nullable PaymentUnavailableReason reason,
      @Nullable PaymentEvent event) {}
}
