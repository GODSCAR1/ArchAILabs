package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** Brechas de P4: identidad económica del cobro HTTP y privacidad del rechazo. */
class CheckoutHttpPaymentContractIT extends CheckoutHttpSupport {
  private static final String EMAIL = "private-email-marker@example.com";
  private static final String TOKEN = "private-token-marker";
  private static final String BODY = "private-body-marker";

  @Test
  @DisplayName("La captura usa sagaId e importe fijado en COP sin datos privados")
  void should_capture_with_saga_id_fixed_amount_and_cop_when_http_checkout_is_accepted()
      throws Exception {
    UUID id = accepted(2);
    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");

    var record =
        kafkaClient().records(CheckoutKafka.PAYMENTS_COMMANDS, id.toString(), 1).getFirst();
    assertThat(record.key()).isEqualTo(id.toString());
    assertThat(record.headers().lastHeader("Authorization")).isNull();
    for (var header : record.headers()) {
      assertThat(new String(header.value(), StandardCharsets.UTF_8))
          .doesNotContain(bearer, EMAIL, TOKEN);
    }
    assertThat(record.value()).doesNotContain(bearer, EMAIL, TOKEN);
    var envelope = JSON.readTree(record.value());
    assertThat(envelope.path("sagaId").asText()).isEqualTo(id.toString());
    assertThat(envelope.path("payload").path("total").decimalValue())
        .isEqualByComparingTo("200.00");
    assertThat(envelope.path("payload").path("currency").asText()).isEqualTo("COP");

    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, id)).isEqualTo(1);
    assertNoAuthorizations();

    sendReply(CheckoutKafka.paymentCaptured(id), id);
    settleCheckout();
    assertThat(orderStatus(id)).isEqualTo("PAID");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isEqualTo(1);
    assertThat(available(product)).isEqualTo(8);
  }

  @Test
  @DisplayName("El rechazo de cobro no filtra datos privados al log")
  void should_not_log_private_data_when_payment_is_declined() throws Exception {
    UUID id = accepted(2);
    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");

    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    root.addAppender(logs);
    try {
      sendReply(declinedWithPrivateData(id), id);
      settleCheckout();
      assertCompensated(id);
      assertNoPrivateData(logs);
    } finally {
      root.detachAppender(logs);
    }
  }

  private void assertCompensated(UUID id) {
    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertThat(sagaState(id)).isEqualTo("FAILED");
    assertThat(sagaReason(id)).isEqualTo("PAYMENT_DECLINED");
    assertThat(available(product)).isEqualTo(10);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isEqualTo(1);
    assertThat(events(id)).containsExactly("order.placed.v1", "order.rejected.v1");
  }

  private void assertNoPrivateData(ListAppender<ILoggingEvent> logs) {
    for (ILoggingEvent event : logs.list) {
      assertThat(event.getFormattedMessage()).doesNotContain(EMAIL, TOKEN, BODY, bearer, "Bearer ");
    }
  }

  private static String declinedWithPrivateData(UUID sagaId) {
    return """
    {"eventId":"%s","type":"PaymentDeclined","version":1,"occurredAt":"2026-12-05T10:15:30Z",
     "sagaId":"%s","payload":{"reason":"PAYMENT_DECLINED","privateEmail":"%s",
     "privateToken":"%s","privateBody":"%s"}}
    """
        .formatted(UUID.randomUUID(), sagaId, EMAIL, TOKEN, BODY);
  }
}
