package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Conversión estricta de escalares del payload; sin coerciones ni texto remoto en errores. */
final class OrderSupportJsonFields {
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

  private OrderSupportJsonFields() {}

  static int integer(JsonNode payload, String field, int minimum, int maximum) {
    JsonNode value = payload.path(field);
    if (!value.isNumber()
        || !value.canConvertToInt()
        || value.decimalValue().stripTrailingZeros().scale() > 0
        || value.intValue() < minimum
        || value.intValue() > maximum) {
      throw reject(field);
    }
    return value.intValue();
  }

  static UUID uuid(JsonNode payload, String field) {
    String value = text(payload, field);
    if (!UUID_PATTERN.matcher(value).matches()) {
      throw reject(field);
    }
    return UUID.fromString(value);
  }

  static String vocabulary(JsonNode payload, String field, Set<String> allowed) {
    String value = text(payload, field);
    if (!allowed.contains(value)) {
      throw reject(field);
    }
    return value;
  }

  static Optional<String> optionalVocabulary(JsonNode payload, String field, Set<String> allowed) {
    return payload.has(field) ? Optional.of(vocabulary(payload, field, allowed)) : Optional.empty();
  }

  static Optional<Instant> deadline(JsonNode payload) {
    if (!payload.has("deadline")) {
      return Optional.empty();
    }
    try {
      return Optional.of(OffsetDateTime.parse(text(payload, "deadline")).toInstant());
    } catch (DateTimeParseException invalid) {
      throw new OrderProjectionRejectedException("invalid-support-deadline", invalid);
    }
  }

  private static String text(JsonNode payload, String field) {
    JsonNode value = payload.path(field);
    if (!value.isString()) {
      throw reject(field);
    }
    return value.asText();
  }

  private static OrderProjectionRejectedException reject(String field) {
    return new OrderProjectionRejectedException("invalid-support-" + field);
  }
}
