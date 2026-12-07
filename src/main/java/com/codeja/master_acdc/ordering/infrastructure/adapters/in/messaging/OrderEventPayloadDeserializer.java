package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.json.JsonMapper;

/** Lee los decimales del payload antes de que el árbol pueda convertirlos a double. */
final class OrderEventPayloadDeserializer extends ValueDeserializer<JsonNode> {
  private static final ObjectReader PAYLOAD =
      JsonMapper.builder()
          .build()
          .readerFor(JsonNode.class)
          .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          // Es un subárbol: el reader del sobre comprueba los tokens posteriores al documento.
          .without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  @Override
  public JsonNode deserialize(JsonParser parser, DeserializationContext context) {
    return PAYLOAD.readValue(parser);
  }
}
