package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.model.StockRejectionReason;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StockReservationReplyMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID EVENT = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));

  @Test
  @DisplayName("Las tres respuestas cumplen su esquema v1")
  void should_match_each_schema_when_mapping_replies() {
    List<StockReservationEvent> events =
        List.of(
            new StockReserved(SAGA),
            new StockRejected(SAGA, StockRejectionReason.INSUFFICIENT_STOCK),
            new StockReleased(SAGA));

    for (StockReservationEvent event : events) {
      JsonNode message = message(event);
      assertThat(schemaErrors(message)).as(event.getClass().getSimpleName()).isEmpty();
      assertThat(message.path("sagaId").asText()).isEqualTo(SAGA.toString());
      assertThat(message.path("eventId").asText()).isEqualTo(EVENT.toString());
      assertThat(message.path("version").asInt()).isEqualTo(1);
      assertThat(message.path("occurredAt").asText()).isEqualTo(AT.toString());
      assertThat(message.has("orderId")).isFalse();
      assertThat(message.has("reservationId")).isFalse();
    }
  }

  @Test
  @DisplayName("Solo el rechazo lleva motivo")
  void should_include_reason_only_when_reply_is_rejected() {
    JsonNode rejected = message(new StockRejected(SAGA, StockRejectionReason.UNKNOWN_PRODUCT));
    JsonNode reserved = message(new StockReserved(SAGA));
    JsonNode released = message(new StockReleased(SAGA));

    assertThat(rejected.path("type").asText()).isEqualTo("StockRejected");
    assertThat(rejected.path("payload").path("reason").asText()).isEqualTo("UNKNOWN_PRODUCT");
    assertThat(reserved.path("payload").isObject()).isTrue();
    assertThat(reserved.path("payload").size()).isZero();
    assertThat(released.path("payload").size()).isZero();
  }

  private static JsonNode message(StockReservationEvent event) {
    return JSON.readTree(StockReservationReplyMapper.toMessage(EVENT, AT, event));
  }

  private static List<String> schemaErrors(JsonNode message) {
    String file =
        switch (message.path("type").asText()) {
          case "StockReserved" -> "stock-reserved.v1.schema.json";
          case "StockRejected" -> "stock-rejected.v1.schema.json";
          case "StockReleased" -> "stock-released.v1.schema.json";
          default -> throw new IllegalArgumentException("unknown reply type");
        };
    return SCHEMAS
        .getSchema(JSON.readTree(Path.of("api", "events", file).toFile()))
        .validate(message)
        .stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }
}
