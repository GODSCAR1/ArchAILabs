package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentKafkaTraceIT extends PaymentCheckoutITSupport {
  private static final String TRACE_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_recovered_parent_when_payment_command_is_consumed() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"),
          TRACEPARENT);
      awaitCheckoutCommandsConsumed();
    }

    String stored =
        jdbc.queryForObject(
            "select traceparent from payments.checkout_reply_outbox where saga_id = ?",
            String.class,
            saga);
    assertThat(stored).startsWith("00-" + TRACE_ID + "-");
  }
}
