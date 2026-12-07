package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import java.math.BigDecimal;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/** Las versiones del sobre son enteros: nunca se truncan las fracciones recibidas. */
final class OrderEventVersionDeserializer extends ValueDeserializer<Integer> {
  @Override
  public Integer deserialize(JsonParser parser, DeserializationContext context) {
    if (!parser.currentToken().isNumeric()) {
      return context.reportInputMismatch(Integer.class, "Expected integral order event version");
    }
    BigDecimal value = parser.getDecimalValue();
    if (value.stripTrailingZeros().scale() > 0
        || value.compareTo(BigDecimal.valueOf(Integer.MIN_VALUE)) < 0
        || value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
      return context.reportInputMismatch(Integer.class, "Expected integral order event version");
    }
    return value.intValueExact();
  }
}
