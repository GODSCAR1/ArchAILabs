package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;

/** Consumidor de los saldos de Inventario; traduce y proyecta, sin lógica de negocio. */
public final class StockLevelEventsListener {
  public static final String STOCK_LEVELS_TOPIC = "inventory.stock-levels";
  public static final String STOCK_LEVELS_GROUP = "catalog-service-stock";
  public static final String STOCK_LEVELS_FACTORY = "stockLevelEventsContainerFactory";
  public static final String STOCK_LEVELS_LISTENER = "stockLevelEventsListener";

  private final ProjectCatalogStockUseCase projectStock;

  public StockLevelEventsListener(ProjectCatalogStockUseCase projectStock) {
    this.projectStock = projectStock;
  }

  @KafkaListener(
      id = StockLevelEventsListener.STOCK_LEVELS_LISTENER,
      topics = STOCK_LEVELS_TOPIC,
      groupId = STOCK_LEVELS_GROUP,
      containerFactory = STOCK_LEVELS_FACTORY)
  void onStockLevelEvent(ConsumerRecord<String, StockLevelEventMessage> record) {
    StockLevelEventMessageMapper.toLevel(record.key(), record.value())
        .ifPresent(level -> projectStock.project(List.of(level)));
  }
}
