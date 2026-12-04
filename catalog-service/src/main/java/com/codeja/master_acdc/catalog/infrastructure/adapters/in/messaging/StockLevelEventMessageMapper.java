package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Traduce el contrato de stock al comando del núcleo; no conoce Kafka ni Spring. */
final class StockLevelEventMessageMapper {
  private static final int SUPPORTED_VERSION = 1;
  private static final String TYPE = "StockLevelChanged";

  private StockLevelEventMessageMapper() {}

  static Optional<StockLevel> toLevel(String key, StockLevelEventMessage message) {
    StockLevelEventMessage checked = requireMessage(message);
    requireSupportedVersion(checked.version());
    String type = requireType(checked.type());
    if (!TYPE.equals(type)) {
      return Optional.empty();
    }
    UUID productId = requireProductId(checked.productId());
    requireOccurrenceFields(checked.eventId(), checked.occurredAt());
    long stockVersion = requireStockVersion(checked.stockVersion());
    int available = requireAvailable(requirePayload(checked.payload()).available());
    requireRanges(stockVersion, available);
    requireKey(key, productId);
    return Optional.of(new StockLevel(productId, available, stockVersion));
  }

  private static StockLevelEventMessage requireMessage(StockLevelEventMessage message) {
    if (message == null) {
      throw new StockLevelEventRejectedException("missing stock level message");
    }
    return message;
  }

  private static void requireSupportedVersion(Integer contractVersion) {
    if (contractVersion == null || contractVersion != SUPPORTED_VERSION) {
      throw new StockLevelEventRejectedException(
          "unsupported stock contract version: " + contractVersion);
    }
  }

  private static String requireType(String type) {
    if (type == null) {
      throw new StockLevelEventRejectedException("missing stock event type");
    }
    return type;
  }

  private static void requireOccurrenceFields(UUID eventId, Instant occurredAt) {
    if (eventId == null || occurredAt == null) {
      throw new StockLevelEventRejectedException("missing stock event identity or occurrence");
    }
  }

  private static StockLevelEventMessage.Payload requirePayload(
      StockLevelEventMessage.Payload payload) {
    if (payload == null) {
      throw new StockLevelEventRejectedException("missing stock payload");
    }
    return payload;
  }

  private static UUID requireProductId(UUID productId) {
    if (productId == null) {
      throw new StockLevelEventRejectedException("missing stock product id");
    }
    return productId;
  }

  private static long requireStockVersion(Long stockVersion) {
    if (stockVersion == null) {
      throw new StockLevelEventRejectedException("missing stock version");
    }
    return stockVersion;
  }

  private static int requireAvailable(Integer available) {
    if (available == null) {
      throw new StockLevelEventRejectedException("missing stock available field");
    }
    return available;
  }

  private static void requireRanges(long stockVersion, int available) {
    if (stockVersion < 1 || available < 0) {
      throw new StockLevelEventRejectedException("invalid stock level range");
    }
  }

  private static void requireKey(String key, UUID productId) {
    if (key == null || !productId.toString().equals(key)) {
      throw new StockLevelEventRejectedException("stock key does not match productId");
    }
  }
}
