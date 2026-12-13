package com.codeja.master_acdc.payments.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentRepliesKafkaRelay;
import io.micrometer.tracing.Tracer;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

class PaymentCheckoutConfigurationTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2031-04-01T10:00:00Z"), ZoneOffset.UTC);
  private final Properties properties = applicationProperties();

  @Test
  @DisplayName("La configuración principal conserva la de P3")
  void should_keep_producer_and_consumer_when_application_properties_are_loaded() {
    assertThat(properties)
        .containsEntry("spring.kafka.producer.acks", "all")
        .containsEntry(
            "spring.kafka.producer.key-serializer",
            "org.apache.kafka.common.serialization.StringSerializer")
        .containsEntry(
            "spring.kafka.producer.value-serializer",
            "org.springframework.kafka.support.serializer.JacksonJsonSerializer")
        .containsEntry("spring.kafka.producer.properties[spring.json.add.type.headers]", "false")
        .containsEntry("spring.kafka.producer.properties[enable.idempotence]", "true")
        .containsEntry(
            "spring.kafka.producer.properties[max.in.flight.requests.per.connection]", "1")
        .containsEntry("spring.kafka.producer.properties[delivery.timeout.ms]", "5000")
        .containsEntry("spring.kafka.producer.properties[request.timeout.ms]", "2000")
        .containsEntry("spring.kafka.producer.properties[max.block.ms]", "5000")
        .containsEntry("spring.kafka.consumer.group-id", "payments-checkout")
        .containsEntry("spring.kafka.consumer.auto-offset-reset", "earliest")
        .containsEntry("spring.kafka.consumer.enable-auto-commit", "false")
        .containsEntry(
            "spring.kafka.consumer.key-deserializer",
            "org.apache.kafka.common.serialization.StringDeserializer")
        .containsEntry(
            "spring.kafka.consumer.value-deserializer",
            "org.springframework.kafka.support.serializer.ErrorHandlingDeserializer")
        .containsEntry(
            "spring.kafka.consumer.properties.spring.deserializer.value.delegate.class",
            "org.springframework.kafka.support.serializer.JacksonJsonDeserializer")
        .containsEntry(
            "spring.kafka.consumer.properties.spring.json.value.default.type",
            "tools.jackson.databind.JsonNode")
        .containsEntry("spring.kafka.consumer.properties.spring.json.use.type.headers", "false")
        .containsEntry("spring.kafka.consumer.properties.allow.auto.create.topics", "false")
        .containsEntry("spring.kafka.listener.ack-mode", "record");
  }

  @Test
  @DisplayName("Los casos de uso abren una transacción por tramo alrededor de la pasarela")
  void should_open_a_transaction_when_use_cases_run() {
    PaymentCheckoutConfiguration configuration = new PaymentCheckoutConfiguration();
    PaymentRepository payments = mock(PaymentRepository.class);
    PaymentGateway gateway = mock(PaymentGateway.class);
    PublishPaymentEvents events = mock(PublishPaymentEvents.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus status = mock(TransactionStatus.class);
    when(manager.getTransaction(any())).thenReturn(status);
    Payment captured = Payment.place(SAGA, ORDER, new BigDecimal("10.00"), "EUR");
    when(payments.saveWithLock(any())).thenReturn(captured);
    when(gateway.capture(SAGA, new BigDecimal("10.00"), "EUR")).thenReturn(CaptureOutcome.APPROVED);
    CapturePaymentUseCase capture =
        configuration.capturePaymentUseCase(payments, gateway, events, CLOCK, manager);

    capture.capture(new CapturePaymentCommand(SAGA, ORDER, new BigDecimal("10.00"), "EUR"));

    verify(manager, times(2)).commit(status);
    assertThat(captured.status()).isEqualTo(PaymentStatus.CAPTURED);
    Payment refunded = Payment.place(SAGA, ORDER, new BigDecimal("10.00"), "EUR");
    refunded.recordCapture(CaptureOutcome.APPROVED, CLOCK.instant());
    refunded.pullEvents();
    when(payments.saveWithLock(any())).thenReturn(refunded);
    RefundPaymentUseCase refund =
        configuration.refundPaymentUseCase(payments, gateway, events, CLOCK, manager);

    refund.refund(new RefundPaymentCommand(SAGA, ORDER));

    verify(manager, times(4)).commit(status);
    assertThat(configuration.paymentCheckoutListener(capture, refund, Tracer.NOOP)).isNotNull();
    assertThat(configuration.scheduledPaymentRepliesRelay(mock(PaymentRepliesKafkaRelay.class)))
        .isNotNull();
  }

  @Test
  @DisplayName("El relay y el importe máximo tienen sus valores iniciales")
  void should_keep_relay_and_max_amount_defaults_when_application_properties_are_loaded() {
    assertThat(properties)
        .containsEntry("payments.checkout.relay.enabled", "${PAYMENTS_CHECKOUT_RELAY_ENABLED:true}")
        .containsEntry(
            "payments.checkout.relay.fixed-delay-ms",
            "${PAYMENTS_CHECKOUT_RELAY_FIXED_DELAY_MS:1000}")
        .containsEntry("payments.max-amount", "${PAYMENTS_MAX_AMOUNT:5000000}");
  }

  @Test
  @DisplayName("Devolución fallida queda en REFUNDING sin responder")
  void should_leave_payment_refunding_without_reply_when_gateway_refund_fails() {
    AbsorbedRefund absorbed = refundWithGatewayFailure();

    assertThat(absorbed.detail().status()).isEqualTo(PaymentStatus.REFUNDING);
    verify(absorbed.manager(), times(1)).commit(absorbed.status());
    verify(absorbed.events(), never()).publish(any());
  }

  @Test
  @DisplayName("Devolución absorbida registra el aviso")
  void should_warn_with_saga_and_cause_when_gateway_refund_is_absorbed() {
    AbsorbedRefund absorbed = refundWithGatewayFailure();

    assertThat(absorbed.logs())
        .filteredOn(event -> event.getLevel() == Level.WARN)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getFormattedMessage()).contains(SAGA.toString());
              assertThat(event.getThrowableProxy().getClassName())
                  .isEqualTo(absorbed.failure().getClass().getName());
            });
  }

  private record AbsorbedRefund(
      PaymentDetail detail,
      PublishPaymentEvents events,
      PlatformTransactionManager manager,
      TransactionStatus status,
      List<ILoggingEvent> logs,
      HttpServerErrorException failure) {}

  private AbsorbedRefund refundWithGatewayFailure() {
    PaymentRepository payments = mock(PaymentRepository.class);
    PaymentGateway gateway = mock(PaymentGateway.class);
    PublishPaymentEvents events = mock(PublishPaymentEvents.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus status = mock(TransactionStatus.class);
    when(manager.getTransaction(any())).thenReturn(status);
    when(payments.saveWithLock(any())).thenReturn(chargedPayment());
    HttpServerErrorException gatewayFailure = serverError();
    doThrow(gatewayFailure).when(gateway).refund(SAGA, new BigDecimal("10.00"), "EUR");
    RefundPaymentUseCase refund = refundUseCase(payments, gateway, events, manager);
    Logger logger = (Logger) LoggerFactory.getLogger(TransactionalRefundPayment.class);
    ListAppender<ILoggingEvent> capture = new ListAppender<>();
    capture.start();
    logger.addAppender(capture);
    try {
      PaymentDetail detail = refund.refund(new RefundPaymentCommand(SAGA, ORDER));
      return new AbsorbedRefund(
          detail, events, manager, status, List.copyOf(capture.list), gatewayFailure);
    } finally {
      logger.detachAppender(capture);
    }
  }

  @Test
  @DisplayName("Devolución rechazada con 4xx no se absorbe")
  void should_propagate_when_gateway_refund_returns_client_error() {
    PaymentRepository payments = mock(PaymentRepository.class);
    PaymentGateway gateway = mock(PaymentGateway.class);
    PublishPaymentEvents events = mock(PublishPaymentEvents.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    Payment charged = chargedPayment();
    when(payments.saveWithLock(any())).thenReturn(charged);
    HttpClientErrorException rejected = clientError();
    doThrow(rejected).when(gateway).refund(SAGA, new BigDecimal("10.00"), "EUR");
    RefundPaymentUseCase refund = refundUseCase(payments, gateway, events, manager);

    assertThatThrownBy(() -> refund.refund(new RefundPaymentCommand(SAGA, ORDER)))
        .isSameAs(rejected);
    assertThat(charged.status()).isEqualTo(PaymentStatus.REFUNDING);
    verify(events, never()).publish(any());
  }

  private static RefundPaymentUseCase refundUseCase(
      PaymentRepository payments,
      PaymentGateway gateway,
      PublishPaymentEvents events,
      PlatformTransactionManager manager) {
    return new PaymentCheckoutConfiguration()
        .refundPaymentUseCase(payments, gateway, events, CLOCK, manager);
  }

  private static Payment chargedPayment() {
    Payment payment = Payment.place(SAGA, ORDER, new BigDecimal("10.00"), "EUR");
    payment.recordCapture(CaptureOutcome.APPROVED, CLOCK.instant());
    payment.pullEvents();
    return payment;
  }

  private static HttpServerErrorException serverError() {
    return HttpServerErrorException.create(
        HttpStatus.SERVICE_UNAVAILABLE, "unavailable", HttpHeaders.EMPTY, new byte[0], null);
  }

  private static HttpClientErrorException clientError() {
    return HttpClientErrorException.create(
        HttpStatus.BAD_REQUEST, "declined", HttpHeaders.EMPTY, new byte[0], null);
  }

  private static Properties applicationProperties() {
    Properties loaded = new Properties();
    try (InputStream stream =
        PaymentCheckoutConfigurationTest.class.getResourceAsStream("/application.properties")) {
      if (stream == null) {
        throw new IllegalStateException("Missing application.properties");
      }
      loaded.load(stream);
    } catch (IOException failure) {
      throw new IllegalStateException("Could not read application.properties", failure);
    }
    return loaded;
  }
}
