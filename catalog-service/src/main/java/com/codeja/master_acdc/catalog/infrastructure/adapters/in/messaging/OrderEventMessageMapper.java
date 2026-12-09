package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.Line;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.SalesAction;
import java.util.List;
import java.util.Optional;

/** Traduce el contrato de eventos al comando del núcleo; no conoce Kafka ni Spring. */
final class OrderEventMessageMapper {
  private static final int SUPPORTED_VERSION = 1;

  private OrderEventMessageMapper() {}

  static Optional<ProjectOrderEventCommand> toCommand(OrderEventMessage message) {
    requireSupportedVersion(message);
    return switch (message.type()) {
      case "OrderPlaced" -> Optional.of(command(message, SalesAction.RESERVE));
      case "OrderConfirmed" -> Optional.of(command(message, SalesAction.SELL));
      case "OrderCancelled" -> Optional.of(command(message, cancellationAction(message)));
      case "OrderRefunded" -> Optional.of(command(message, SalesAction.REVERT));
      case "OrderRejected" -> Optional.of(command(message, SalesAction.RELEASE));
      case "OrderPaymentStarted", "OrderPaymentAbandoned" -> Optional.empty();
      default -> Optional.empty();
    };
  }

  private static void requireSupportedVersion(OrderEventMessage message) {
    boolean supportedProgress =
        "OrderCheckoutProgressed".equals(message.type()) && message.version() == 2;
    if (message.version() != SUPPORTED_VERSION && !supportedProgress) {
      throw new OrderEventRejectedException("unsupported contract version: " + message.version());
    }
  }

  private static SalesAction cancellationAction(OrderEventMessage message) {
    String fromStatus = payload(message).fromStatus();
    if ("PENDING".equals(fromStatus) || "PAYING".equals(fromStatus)) {
      return SalesAction.RELEASE;
    }
    if ("PAID".equals(fromStatus)) {
      return SalesAction.REVERT;
    }
    throw new OrderEventRejectedException("unsupported cancellation from status: " + fromStatus);
  }

  private static ProjectOrderEventCommand command(OrderEventMessage message, SalesAction action) {
    List<Line> lines =
        payload(message).lines().stream()
            .map(line -> new Line(line.productId(), line.quantity()))
            .toList();
    return new ProjectOrderEventCommand(action, message.eventId(), message.occurredAt(), lines);
  }

  private static OrderEventMessage.Payload payload(OrderEventMessage message) {
    OrderEventMessage.Payload payload = message.payload();
    if (payload == null) {
      throw new OrderEventRejectedException("missing payload");
    }
    return payload;
  }
}
