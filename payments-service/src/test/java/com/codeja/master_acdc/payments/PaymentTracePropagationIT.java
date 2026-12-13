package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentTracePropagationIT extends PaymentCheckoutITSupport {
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";

  @Test
  @DisplayName("Captura correlaciona pedido con método card")
  void should_propagate_trace_id_when_payment_calls_gateway() {
    UUID saga = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    try (PaymentCheckoutKafkaProbe probe = probe()) {
      probe.sendCommand(
          saga.toString(),
          PaymentCheckoutFixtures.capture(saga, order, "10.00", "EUR"),
          TRACEPARENT);
      awaitCheckoutCommandsConsumed();
    }

    var requests =
        wiremock().getServeEvents().stream()
            .map(event -> event.getRequest())
            .filter(request -> request.getUrl().startsWith("/payments"))
            .toList();
    assertThat(requests).isNotEmpty();
    assertThat(requests.getFirst().getHeader("traceparent")).startsWith("00-" + TRACE_ID + "-");
    assertThat(status(saga)).isEqualTo("CAPTURED");
  }
}
