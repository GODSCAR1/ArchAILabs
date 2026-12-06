package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * Consumidor del orquestador: solo valida/traduce la respuesta y llama al caso de uso
 * transaccional; no confirma el offset antes de terminar el procesamiento.
 */
public final class CheckoutRepliesListener {
  static final String GROUP_ID = "checkout-orchestrator";
  static final String CONTAINER_ID = "checkoutRepliesListener";
  static final String TOPIC = "ordering.checkout-replies";

  private final HandleCheckoutReplyUseCase replies;

  public CheckoutRepliesListener(HandleCheckoutReplyUseCase replies) {
    this.replies = replies;
  }

  @KafkaListener(
      id = CONTAINER_ID,
      topics = TOPIC,
      groupId = GROUP_ID,
      containerFactory = "checkoutRepliesContainerFactory")
  public void onReply(ConsumerRecord<String, CheckoutReplyMessage> record) {
    replies.handle(CheckoutReplyKafkaMapper.toReply(record.key(), record.value()));
  }
}
