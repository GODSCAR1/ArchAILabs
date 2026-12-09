package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * Consumidor del participante de Facturación. Solo traduce el sobre y llama al caso de uso
 * transaccional; el offset no se confirma antes de terminar el procesamiento.
 */
public final class BillingCommandListener {
  static final String GROUP_ID = "billing-checkout";
  static final String CONTAINER_ID = "billingCommandListener";
  static final String TOPIC = "billing.checkout-commands";

  private final IssueInvoiceUseCase issueInvoice;

  public BillingCommandListener(IssueInvoiceUseCase issueInvoice) {
    this.issueInvoice = issueInvoice;
  }

  @KafkaListener(
      id = CONTAINER_ID,
      topics = TOPIC,
      groupId = GROUP_ID,
      containerFactory = "billingCheckoutContainerFactory")
  public void onCommand(ConsumerRecord<String, BillingCheckoutMessage> record) {
    issueInvoice.issue(BillingCommandMapper.toCommand(record.key(), record.value()));
  }
}
