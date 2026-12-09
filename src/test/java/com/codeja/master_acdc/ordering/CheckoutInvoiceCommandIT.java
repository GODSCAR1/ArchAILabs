package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class CheckoutInvoiceCommandIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Comando de factura llega al canal contractual de Facturación")
  void should_publish_invoice_command_when_payment_is_captured() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");

    handleReply.handle(new CheckoutReply.PaymentCaptured(saga));
    checkoutRelay.publishPending();

    ConsumerRecord<String, String> record =
        kafkaClient().records(CheckoutKafka.BILLING_COMMANDS, saga.toString(), 1).getFirst();
    JsonNode message = CheckoutHttpSupport.JSON.readTree(record.value());
    assertThat(record.key()).isEqualTo(saga.toString());
    assertThat(message.path("type").asText()).isEqualTo("IssueInvoice");
    assertThat(message.path("version").asInt()).isEqualTo(1);
    assertThat(message.path("sagaId").asText()).isEqualTo(saga.toString());
    assertThat(message.path("orderId").asText()).isEqualTo(order.id().toString());
    assertThat(message.path("payload").path("total").decimalValue()).isEqualByComparingTo("25.30");
    assertThat(message.path("payload").path("currency").asText()).isEqualTo("EUR");
    assertThat(events(order.id())).containsExactly("order.confirmed.v1");

    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
  }
}
