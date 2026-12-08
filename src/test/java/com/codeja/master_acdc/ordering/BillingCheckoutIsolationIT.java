package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.billing.infrastructure.config.BillingCheckoutConfiguration;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BillingCheckoutIsolationIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Participante instalado conserva el checkout anterior")
  void should_keep_previous_checkout_when_billing_participant_is_installed() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(available(PRODUCT)).isEqualTo(8);
    assertThat(invoices()).isZero();
    assertThat(billingReplies()).isZero();
    assertThat(
            kafkaClient()
                .noRecords(
                    BillingCheckoutConfiguration.COMMANDS_TOPIC,
                    saga.toString(),
                    Duration.ofSeconds(1)))
        .isTrue();
    assertThat(progressTypes(order.id())).isNotEmpty().containsOnly("order.checkout-progressed.v1");
  }

  private int invoices() {
    return jdbc.queryForObject("select count(*) from billing_invoice", Integer.class);
  }

  private int billingReplies() {
    return jdbc.queryForObject("select count(*) from billing_checkout_outbox", Integer.class);
  }

  private List<String> progressTypes(UUID orderId) {
    return jdbc.queryForList(
        """
        select event_type from outbox_event
        where aggregate_id = ? and event_type like 'order.checkout-progressed.%'
        """,
        String.class, orderId);
  }
}
