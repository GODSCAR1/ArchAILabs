package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.net.ConnectException;
import java.net.SocketException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class PaymentGatewayInvokerTest {
  private final PaymentGatewayClient client = mock(PaymentGatewayClient.class);
  private final PaymentGatewayInvoker invoker = new PaymentGatewayInvoker(client);

  @Test
  @DisplayName("Una respuesta correcta no marca la petición como enviada")
  void should_keep_context_unsent_when_gateway_answers() {
    PaymentGatewayCallContext context = new PaymentGatewayCallContext();

    invoker.capture(context, "capture-key", "10.00", "COP");

    assertThat(context.sent()).isFalse();
    verify(client).capture("capture-key", new PaymentGatewayClient.CaptureRequest("10.00", "COP"));
  }

  @Test
  @DisplayName("Un reset tras enviar marca la petición como enviada")
  void should_mark_context_sent_when_connection_resets() {
    doThrowConnection(new ResourceAccessException("reset", new SocketException("reset")));
    PaymentGatewayCallContext context = new PaymentGatewayCallContext();

    assertThatThrownBy(() -> invoker.capture(context, "capture-key", "10.00", "COP"))
        .isInstanceOf(ResourceAccessException.class);
    assertThat(context.sent()).isTrue();
  }

  @Test
  @DisplayName("Una conexión rechazada no marca la petición como enviada")
  void should_keep_context_unsent_when_connection_is_refused() {
    doThrowConnection(new ResourceAccessException("refused", new ConnectException("refused")));
    PaymentGatewayCallContext context = new PaymentGatewayCallContext();

    assertThatThrownBy(() -> invoker.capture(context, "capture-key", "10.00", "COP"))
        .isInstanceOf(ResourceAccessException.class);
    assertThat(context.sent()).isFalse();
  }

  @Test
  @DisplayName("La devolución viaja con su clave y su importe")
  void should_refund_with_key_and_amount_when_it_succeeds() {
    UUID sagaId = UUID.randomUUID();

    invoker.refund("refund-key", sagaId, "10.00", "COP");

    verify(client)
        .refund("refund-key", sagaId, new PaymentGatewayClient.RefundRequest("10.00", "COP"));
  }

  private void doThrowConnection(RuntimeException failure) {
    doThrow(failure).when(client).capture(anyString(), any());
  }
}
