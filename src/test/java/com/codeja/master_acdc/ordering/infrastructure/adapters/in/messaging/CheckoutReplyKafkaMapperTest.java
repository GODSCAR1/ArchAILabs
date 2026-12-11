package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.CheckoutReplyRejectedException;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutReplyKafkaMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID EVENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final String AT = "2026-12-05T10:15:30Z";

  @Test
  @DisplayName("Siete respuestas válidas alcanzan el coordinador")
  void should_map_every_reply_when_message_is_valid() {
    assertThat(CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder("StockReserved").build()))
        .isEqualTo(new CheckoutReply.StockReserved(SAGA));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder("PaymentCaptured").build()))
        .isEqualTo(new CheckoutReply.PaymentCaptured(SAGA));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder("PaymentDeclined").build()))
        .isEqualTo(new CheckoutReply.PaymentDeclined(SAGA));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(
                SAGA.toString(),
                builder("PaymentUnavailable").payload("PAYMENT_GATEWAY_UNAVAILABLE").build()))
        .isEqualTo(
            new CheckoutReply.PaymentUnavailable(
                SAGA, CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(
                SAGA.toString(),
                builder("PaymentUnavailable").payload("PAYMENT_CAPACITY_EXCEEDED").build()))
        .isEqualTo(
            new CheckoutReply.PaymentUnavailable(
                SAGA, CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder("PaymentRefunded").build()))
        .isEqualTo(new CheckoutReply.PaymentRefunded(SAGA));
    assertThat(CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder("StockReleased").build()))
        .isEqualTo(new CheckoutReply.StockReleased(SAGA));
    assertThat(
            CheckoutReplyKafkaMapper.toReply(
                SAGA.toString(), builder("StockRejected").payload("INSUFFICIENT_STOCK").build()))
        .isEqualTo(new CheckoutReply.StockRejected(SAGA, CheckoutFailureReason.INSUFFICIENT_STOCK));
  }

  @Test
  @DisplayName("Respuesta de factura emitida válida alcanza el coordinador")
  void should_map_invoice_issued_when_message_is_valid() {
    CheckoutReplyMessage message = builder("InvoiceIssued").invoicePayload().build();

    assertThat(CheckoutReplyKafkaMapper.toReply(SAGA.toString(), message))
        .isEqualTo(new CheckoutReply.InvoiceIssued(SAGA));
  }

  @Test
  @DisplayName("Reserva cancelada se traduce sin ampliar motivos")
  void should_translate_cancelled_reservation_when_stock_is_rejected() {
    CheckoutReply reply =
        CheckoutReplyKafkaMapper.toReply(
            SAGA.toString(), builder("StockRejected").payload("RESERVATION_CANCELLED").build());

    assertThat(reply)
        .isEqualTo(new CheckoutReply.StockRejected(SAGA, CheckoutFailureReason.INVENTORY_TIMEOUT));
  }

  @Test
  @DisplayName("Respuesta inválida no modifica la compra")
  void should_reject_reply_when_required_field_is_invalid() {
    assertThatThrownBy(() -> CheckoutReplyKafkaMapper.toReply(SAGA.toString(), null))
        .isInstanceOf(CheckoutReplyRejectedException.class);
    reject(builder("StockReserved").eventId(null));
    reject(builder("StockReserved").type(null));
    reject(builder("StockReserved").type("Unknown"));
    reject(builder("StockReserved").version(null));
    reject(builder("StockReserved").version(new BigDecimal("2")));
    reject(builder("StockReserved").version(new BigDecimal("1.5")));
    reject(builder("StockReserved").occurredAt(null));
    reject(builder("StockReserved").occurredAt("2026-12-05 10:15"));
    reject(builder("StockReserved").sagaId(null));
    reject(builder("StockReserved").noPayload());
    reject(builder("StockRejected").noPayload());
    reject(builder("StockRejected").payload("OTHER"));
    reject(builder("PaymentUnavailable").noPayload());
    reject(builder("PaymentUnavailable").payload("PAYMENT_DECLINED"));
  }

  @Test
  void should_reject_reply_when_key_does_not_match_saga() {
    CheckoutReplyMessage message = builder("StockReserved").build();

    assertThatThrownBy(() -> CheckoutReplyKafkaMapper.toReply(null, message))
        .isInstanceOf(CheckoutReplyRejectedException.class);
    assertThatThrownBy(
            () -> CheckoutReplyKafkaMapper.toReply(UUID.randomUUID().toString(), message))
        .isInstanceOf(CheckoutReplyRejectedException.class);
    assertThatThrownBy(() -> CheckoutReplyKafkaMapper.toReply("no-es-un-uuid", message))
        .isInstanceOf(CheckoutReplyRejectedException.class);
  }

  private static void reject(Builder builder) {
    assertThatThrownBy(() -> CheckoutReplyKafkaMapper.toReply(SAGA.toString(), builder.build()))
        .isInstanceOf(CheckoutReplyRejectedException.class);
  }

  private static Builder builder(String type) {
    return new Builder().type(type);
  }

  private static final class Builder {
    private UUID eventId = EVENT;
    private String type;
    private BigDecimal version = BigDecimal.ONE;
    private String occurredAt = AT;
    private UUID sagaId = SAGA;
    private CheckoutReplyMessage.Payload payload =
        new CheckoutReplyMessage.Payload(null, null, null);

    private Builder type(String value) {
      this.type = value;
      return this;
    }

    private Builder eventId(UUID value) {
      this.eventId = value;
      return this;
    }

    private Builder version(BigDecimal value) {
      this.version = value;
      return this;
    }

    private Builder occurredAt(String value) {
      this.occurredAt = value;
      return this;
    }

    private Builder sagaId(UUID value) {
      this.sagaId = value;
      return this;
    }

    private Builder payload(String reason) {
      this.payload = new CheckoutReplyMessage.Payload(reason, null, null);
      return this;
    }

    private Builder invoicePayload() {
      this.payload = new CheckoutReplyMessage.Payload(null, "invoice-1", AT);
      return this;
    }

    private Builder noPayload() {
      this.payload = null;
      return this;
    }

    private CheckoutReplyMessage build() {
      return new CheckoutReplyMessage(eventId, type, version, occurredAt, sagaId, payload);
    }
  }
}
