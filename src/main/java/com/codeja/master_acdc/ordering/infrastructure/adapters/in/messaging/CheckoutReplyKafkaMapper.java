package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.CheckoutReplyRejectedException;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Traduce el sobre v1 a la entrada del coordinador. Valida tipo, versión integral, UUID, fecha con
 * zona, payload y clave igual a {@code sagaId}; admite campos adicionales.
 */
final class CheckoutReplyKafkaMapper {
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final String STOCK_REJECTED = "StockRejected";

  private CheckoutReplyKafkaMapper() {}

  static CheckoutReply toReply(@Nullable String key, @Nullable CheckoutReplyMessage message) {
    if (message == null) {
      throw reject("message");
    }
    String type = envelope(message);
    UUID sagaId = saga(message);
    validateKey(key, sagaId);
    return reply(type, sagaId, message.payload());
  }

  private static String envelope(CheckoutReplyMessage message) {
    if (message.eventId() == null) {
      throw reject("eventId");
    }
    String type = message.type();
    if (type == null) {
      throw reject("type");
    }
    BigDecimal version = message.version();
    if (version == null
        || version.stripTrailingZeros().scale() > 0
        || version.compareTo(BigDecimal.ONE) != 0) {
      throw reject("version");
    }
    requireInstant(message.occurredAt());
    if (message.payload() == null) {
      throw reject("payload");
    }
    return type;
  }

  private static UUID saga(CheckoutReplyMessage message) {
    UUID sagaId = message.sagaId();
    if (sagaId == null) {
      throw reject("sagaId");
    }
    return sagaId;
  }

  private static CheckoutReply reply(
      String type, UUID sagaId, CheckoutReplyMessage.@Nullable Payload payload) {
    return switch (type) {
      case "StockReserved" -> new CheckoutReply.StockReserved(sagaId);
      case STOCK_REJECTED -> new CheckoutReply.StockRejected(sagaId, reason(payload));
      case "PaymentCaptured" -> new CheckoutReply.PaymentCaptured(sagaId);
      case "PaymentDeclined" -> new CheckoutReply.PaymentDeclined(sagaId);
      case "PaymentUnavailable" ->
          new CheckoutReply.PaymentUnavailable(sagaId, unavailableReason(payload));
      case "PaymentRefunded" -> new CheckoutReply.PaymentRefunded(sagaId);
      case "StockReleased" -> new CheckoutReply.StockReleased(sagaId);
      case "InvoiceIssued" -> new CheckoutReply.InvoiceIssued(sagaId);
      default -> throw reject("type");
    };
  }

  private static CheckoutFailureReason reason(CheckoutReplyMessage.@Nullable Payload payload) {
    if (payload == null) {
      throw reject("reason");
    }
    String reason = payload.reason();
    if (reason == null) {
      throw reject("reason");
    }
    return switch (reason) {
      case "INSUFFICIENT_STOCK" -> CheckoutFailureReason.INSUFFICIENT_STOCK;
      case "UNKNOWN_PRODUCT" -> CheckoutFailureReason.UNKNOWN_PRODUCT;
      case "RESERVATION_CANCELLED" -> CheckoutFailureReason.INVENTORY_TIMEOUT;
      default -> throw reject("reason");
    };
  }

  private static CheckoutFailureReason unavailableReason(
      CheckoutReplyMessage.@Nullable Payload payload) {
    if (payload == null) {
      throw reject("reason");
    }
    String reason = payload.reason();
    if (reason == null) {
      throw reject("reason");
    }
    return switch (reason) {
      case "PAYMENT_GATEWAY_UNAVAILABLE" -> CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE;
      case "PAYMENT_CAPACITY_EXCEEDED" -> CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED;
      default -> throw reject("reason");
    };
  }

  private static void validateKey(@Nullable String key, UUID sagaId) {
    if (key == null || !UUID_PATTERN.matcher(key).matches()) {
      throw reject("key");
    }
    if (!UUID.fromString(key).equals(sagaId)) {
      throw reject("key");
    }
  }

  private static void requireInstant(@Nullable String occurredAt) {
    if (occurredAt == null) {
      throw reject("occurredAt");
    }
    try {
      OffsetDateTime.parse(occurredAt);
    } catch (DateTimeParseException invalid) {
      throw new CheckoutReplyRejectedException("occurredAt", invalid);
    }
  }

  private static CheckoutReplyRejectedException reject(String code) {
    return new CheckoutReplyRejectedException(code);
  }
}
