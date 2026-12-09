package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.inventory.application.port.CheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * Consumidor del participante de Inventario. Solo traduce el sobre y llama a los casos de uso
 * transaccionales; el offset no se confirma antes de terminar el procesamiento.
 */
public final class InventoryCheckoutCommandListener {
  static final String GROUP_ID = "inventory-checkout";
  static final String CONTAINER_ID = "inventoryCheckoutCommandListener";
  static final String TOPIC = "inventory.checkout-commands";

  private final ReserveCheckoutStockUseCase reserve;
  private final ReleaseCheckoutStockUseCase release;

  public InventoryCheckoutCommandListener(
      ReserveCheckoutStockUseCase reserve, ReleaseCheckoutStockUseCase release) {
    this.reserve = reserve;
    this.release = release;
  }

  @KafkaListener(
      id = CONTAINER_ID,
      topics = TOPIC,
      groupId = GROUP_ID,
      containerFactory = "inventoryCheckoutContainerFactory")
  public void onCommand(ConsumerRecord<String, InventoryCheckoutMessage> record) {
    CheckoutStockCommand command =
        InventoryCheckoutCommandMapper.toCommand(record.key(), record.value());
    switch (command) {
      case ReserveCheckoutStockCommand reservation -> reserve.reserve(reservation);
      case ReleaseCheckoutStockCommand compensation -> release.release(compensation);
    }
  }
}
