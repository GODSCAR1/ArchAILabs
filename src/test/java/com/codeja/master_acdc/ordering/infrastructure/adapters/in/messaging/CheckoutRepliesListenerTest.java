package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.CheckoutReplyRejectedException;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.math.BigDecimal;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutRepliesListenerTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID EVENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final String AT = "2026-12-05T10:15:30Z";

  private final HandleCheckoutReplyUseCase useCase = mock(HandleCheckoutReplyUseCase.class);
  private final CheckoutRepliesListener listener = new CheckoutRepliesListener(useCase);

  @Test
  @DisplayName("Seis respuestas válidas alcanzan el coordinador")
  void should_call_coordinator_when_reply_is_valid() {
    listener.onReply(
        record(
            new CheckoutReplyMessage(
                EVENT,
                "PaymentCaptured",
                BigDecimal.ONE,
                AT,
                SAGA,
                new CheckoutReplyMessage.Payload(null, null, null))));

    verify(useCase).handle(new CheckoutReply.PaymentCaptured(SAGA));
  }

  @Test
  @DisplayName("Respuesta inválida no modifica la compra")
  void should_reject_without_calling_coordinator_when_reply_is_invalid() {
    assertThatThrownBy(
            () ->
                listener.onReply(
                    record(
                        new CheckoutReplyMessage(
                            null,
                            "StockReserved",
                            BigDecimal.ONE,
                            AT,
                            SAGA,
                            new CheckoutReplyMessage.Payload(null, null, null)))))
        .isInstanceOf(CheckoutReplyRejectedException.class);

    verifyNoInteractions(useCase);
  }

  private static ConsumerRecord<String, CheckoutReplyMessage> record(CheckoutReplyMessage message) {
    return new ConsumerRecord<>(CheckoutRepliesListener.TOPIC, 0, 0L, SAGA.toString(), message);
  }
}
