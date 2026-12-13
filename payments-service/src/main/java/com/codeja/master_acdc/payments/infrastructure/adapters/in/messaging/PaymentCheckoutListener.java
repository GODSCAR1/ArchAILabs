package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.exception.PaymentConflictException;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.jspecify.annotations.Nullable;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;

/** Traduce los comandos del checkout y llama al caso de uso; no contiene reglas de negocio. */
public final class PaymentCheckoutListener {
  static final String CONTAINER_ID = "paymentsCheckoutListener";
  static final String TOPIC = "payments.checkout-commands";
  static final String GROUP_ID = "payments-checkout";
  static final String CONTAINER_FACTORY = "paymentsCheckoutContainerFactory";
  // «Semántica de las métricas de negocio» (lab S26): hoy la tienda solo cobra con tarjeta.
  static final String PAYMENT_METHOD = "card";

  private final CapturePaymentUseCase capture;
  private final RefundPaymentUseCase refund;
  private final Tracer tracer;

  public PaymentCheckoutListener(
      CapturePaymentUseCase capture, RefundPaymentUseCase refund, Tracer tracer) {
    this.capture = capture;
    this.refund = refund;
    this.tracer = tracer;
  }

  @KafkaListener(
      id = CONTAINER_ID,
      topics = TOPIC,
      groupId = GROUP_ID,
      containerFactory = CONTAINER_FACTORY)
  public void onCheckoutCommand(ConsumerRecord<String, JsonNode> record) {
    PaymentCheckoutCommand command =
        PaymentCheckoutMessageMapper.from(record.value(), record.key());
    try {
      dispatch(command);
    } catch (PaymentConflictException conflict) {
      throw new PaymentCheckoutCommandRejectedException(conflict.getMessage(), conflict);
    }
  }

  private PaymentDetail dispatch(PaymentCheckoutCommand command) {
    return switch (command.type()) {
      case CAPTURE_PAYMENT ->
          capture(
              new CapturePaymentCommand(
                  command.sagaId(),
                  command.orderId(),
                  requiredTotal(command),
                  requiredCurrency(command)));
      case REFUND_PAYMENT ->
          refund.refund(new RefundPaymentCommand(command.sagaId(), command.orderId()));
    };
  }

  private PaymentDetail capture(CapturePaymentCommand command) {
    Span span =
        tracer
            .nextSpan()
            .name("payment capture")
            .tag("order.id", command.orderId().toString())
            .tag("payment.method", PAYMENT_METHOD)
            .start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      return capture.capture(command);
    } finally {
      span.end();
    }
  }

  private static BigDecimal requiredTotal(PaymentCheckoutCommand command) {
    @Nullable BigDecimal total = command.total();
    if (total == null) {
      throw new PaymentCheckoutCommandRejectedException("CapturePayment requires a total");
    }
    return total;
  }

  private static String requiredCurrency(PaymentCheckoutCommand command) {
    @Nullable String currency = command.currency();
    if (currency == null) {
      throw new PaymentCheckoutCommandRejectedException("CapturePayment requires a currency");
    }
    return currency;
  }
}
