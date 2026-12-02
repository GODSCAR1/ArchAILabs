package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import java.util.Optional;
import tools.jackson.databind.JsonNode;

final class OrderProjectionJson {
  private OrderProjectionJson() {}

  static String text(JsonNode node, String field) {
    if (!node.path(field).isString()) {
      throw new IllegalArgumentException("missing-event-field");
    }
    return node.path(field).asText();
  }

  static String nullableText(JsonNode node, String field) {
    if (node.path(field).isNull()) {
      return null;
    }
    return text(node, field);
  }

  static int integer(JsonNode node, String field) {
    if (!node.path(field).isIntegralNumber() || !node.path(field).canConvertToInt()) {
      throw new IllegalArgumentException("invalid-event-integer");
    }
    return node.path(field).asInt();
  }

  static Optional<String> fixedAmount(JsonNode payload) {
    JsonNode amount = payload.path("fixedAmount");
    if (amount.isMissingNode() || amount.isNull()) {
      return Optional.empty();
    }
    return Optional.of(amount.isNumber() ? amount.decimalValue().toPlainString() : amount.asText());
  }
}
