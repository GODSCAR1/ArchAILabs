package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.inventory.application.port.CheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Traduce el sobre v1 a un comando de aplicación y valida estrictamente: tipo y versión exactos,
 * UUID, fecha con zona, clave igual a {@code sagaId}, líneas no vacías, productos distintos y
 * cantidades enteras de 1 a 2147483647. Los campos adicionales se ignoran.
 */
final class InventoryCheckoutCommandMapper {

  private InventoryCheckoutCommandMapper() {}

  static CheckoutStockCommand toCommand(
      @Nullable String key, @Nullable InventoryCheckoutMessage message) {
    String type = envelope(message);
    Identity identity = identity(key, message);
    return switch (type) {
      case "ReserveStock" ->
          new ReserveCheckoutStockCommand(
              identity.sagaId(),
              identity.orderId(),
              lines(message == null ? null : message.payload()));
      case "ReleaseStock" -> new ReleaseCheckoutStockCommand(identity.sagaId(), identity.orderId());
      default -> throw reject("type");
    };
  }

  private static String envelope(@Nullable InventoryCheckoutMessage message) {
    if (message == null) {
      throw reject("message");
    }
    if (message.eventId() == null) {
      throw reject("eventId");
    }
    String type = message.type();
    if (type == null) {
      throw reject("type");
    }
    Integer version = message.version();
    if (version == null || version != 1) {
      throw reject("version");
    }
    requireInstant(message.occurredAt());
    return type;
  }

  private static Identity identity(
      @Nullable String key, @Nullable InventoryCheckoutMessage message) {
    if (message == null) {
      throw reject("message");
    }
    UUID sagaId = message.sagaId();
    if (sagaId == null) {
      throw reject("sagaId");
    }
    UUID orderId = message.orderId();
    if (orderId == null) {
      throw reject("orderId");
    }
    if (key == null || !key.equals(sagaId.toString())) {
      throw reject("key");
    }
    return new Identity(sagaId, orderId);
  }

  private record Identity(UUID sagaId, UUID orderId) {}

  private static List<StockLine> lines(InventoryCheckoutMessage.@Nullable Payload payload) {
    if (payload == null) {
      throw reject("lines");
    }
    List<InventoryCheckoutMessage.Line> rawLines = payload.lines();
    if (rawLines == null || rawLines.isEmpty()) {
      throw reject("lines");
    }
    Set<UUID> products = new HashSet<>();
    List<StockLine> lines = new ArrayList<>();
    for (InventoryCheckoutMessage.Line line : rawLines) {
      lines.add(line(line, products));
    }
    return List.copyOf(lines);
  }

  private static StockLine line(InventoryCheckoutMessage.@Nullable Line line, Set<UUID> products) {
    if (line == null) {
      throw reject("line");
    }
    UUID productId = line.productId();
    Integer quantity = line.quantity();
    if (productId == null || quantity == null) {
      throw reject("line");
    }
    if (quantity < 1) {
      throw reject("quantity");
    }
    if (!products.add(productId)) {
      throw reject("productId");
    }
    return new StockLine(productId, quantity);
  }

  private static void requireInstant(@Nullable String occurredAt) {
    if (occurredAt == null) {
      throw reject("occurredAt");
    }
    try {
      OffsetDateTime.parse(occurredAt);
    } catch (DateTimeParseException invalid) {
      throw new InventoryCheckoutCommandRejectedException("occurredAt", invalid);
    }
  }

  private static InventoryCheckoutCommandRejectedException reject(String code) {
    return new InventoryCheckoutCommandRejectedException(code);
  }
}
