package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.payments.domain.model.CheckoutAmount;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Traduce bytes ya deserializados de {@code payments.checkout-commands} a un comando de aplicación.
 * Valida sin coerción y conserva el decimal exacto que llega en el JSON.
 */
final class PaymentCheckoutMessageMapper {
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final String CAPTURE = "CapturePayment";
  private static final String REFUND = "RefundPayment";

  private PaymentCheckoutMessageMapper() {}

  static PaymentCheckoutCommand from(JsonNode root, @Nullable String key) {
    if (root == null || !root.isObject()) {
      throw rejected("the envelope must be an object");
    }
    uuid(root, "eventId");
    String type = text(root, "type");
    requireVersion(root);
    occurredAt(root);
    UUID sagaId = uuid(root, "sagaId");
    UUID orderId = uuid(root, "orderId");
    JsonNode payload = object(root, "payload");
    validateKey(key, sagaId);
    return switch (type) {
      case CAPTURE -> capture(sagaId, orderId, payload);
      case REFUND ->
          new PaymentCheckoutCommand(
              PaymentCheckoutType.REFUND_PAYMENT, sagaId, orderId, null, null);
      default -> throw rejected("unsupported command type");
    };
  }

  private static PaymentCheckoutCommand capture(UUID sagaId, UUID orderId, JsonNode payload) {
    return new PaymentCheckoutCommand(
        PaymentCheckoutType.CAPTURE_PAYMENT, sagaId, orderId, total(payload), currency(payload));
  }

  private static BigDecimal total(JsonNode payload) {
    JsonNode node = payload.path("total");
    if (!node.isNumber()) {
      throw rejected("total must be a JSON number");
    }
    BigDecimal total = node.decimalValue();
    if (total.signum() < 0 || total.compareTo(CheckoutAmount.MAX_TOTAL) > 0) {
      throw rejected("total is outside the contractual range");
    }
    if (total.remainder(CENT).signum() != 0) {
      throw rejected("total must be a multiple of 0.01");
    }
    return total;
  }

  private static String currency(JsonNode payload) {
    JsonNode node = payload.path("currency");
    if (!node.isString() || !CURRENCY.matcher(node.asText()).matches()) {
      throw rejected("currency must match ^[A-Z]{3}$");
    }
    return node.asText();
  }

  private static void validateKey(@Nullable String key, UUID sagaId) {
    if (key == null || !UUID_PATTERN.matcher(key).matches()) {
      throw rejected("the record key must be the sagaId");
    }
    if (!UUID.fromString(key).equals(sagaId)) {
      throw rejected("the record key must equal sagaId");
    }
  }

  private static void requireVersion(JsonNode root) {
    JsonNode version = root.path("version");
    if (!version.isIntegralNumber() || !version.canConvertToInt() || version.asInt() != 1) {
      throw rejected("unsupported contract version");
    }
  }

  private static void occurredAt(JsonNode root) {
    String value = text(root, "occurredAt");
    try {
      OffsetDateTime.parse(value);
    } catch (DateTimeParseException invalid) {
      throw new PaymentCheckoutCommandRejectedException("occurredAt must include a zone", invalid);
    }
  }

  private static UUID uuid(JsonNode root, String field) {
    String value = text(root, field);
    if (!UUID_PATTERN.matcher(value).matches()) {
      throw rejected(field + " must be a UUID");
    }
    return UUID.fromString(value);
  }

  private static JsonNode object(JsonNode root, String field) {
    JsonNode node = root.path(field);
    if (!node.isObject()) {
      throw rejected(field + " must be an object");
    }
    return node;
  }

  private static String text(JsonNode root, String field) {
    JsonNode node = root.path(field);
    if (!node.isString()) {
      throw rejected(field + " must be a string");
    }
    return node.asText();
  }

  private static PaymentCheckoutCommandRejectedException rejected(String message) {
    return new PaymentCheckoutCommandRejectedException(message);
  }
}
