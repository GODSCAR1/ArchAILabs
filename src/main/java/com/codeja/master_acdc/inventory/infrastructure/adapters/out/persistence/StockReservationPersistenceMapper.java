package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.model.ReservationState;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.model.StockReservationOutcome;
import com.codeja.master_acdc.inventory.domain.model.StockReservationSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** Conversión entre la reserva de checkout y su fila de {@code stock_reservation}. */
final class StockReservationPersistenceMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private StockReservationPersistenceMapper() {}

  record Row(
      UUID sagaId,
      UUID orderId,
      String state,
      @Nullable String lines,
      @Nullable String reserveResult,
      boolean cancelledBeforeCreation) {}

  static StockReservation toDomain(Row row) {
    return StockReservation.restore(
        new StockReservationSnapshot(
            row.sagaId(),
            row.orderId(),
            ReservationState.valueOf(row.state()),
            row.lines() == null ? null : toLines(row.lines()),
            row.reserveResult() == null
                ? null
                : StockReservationOutcome.valueOf(row.reserveResult()),
            row.cancelledBeforeCreation()));
  }

  static @Nullable String linesJson(StockReservation reservation) {
    return reservation.lines().map(StockReservationPersistenceMapper::writeLines).orElse(null);
  }

  private static String writeLines(List<StockLine> lines) {
    ArrayNode array = JSON.createArrayNode();
    for (StockLine line : lines) {
      array
          .addObject()
          .put("productId", line.productId().toString())
          .put("quantity", line.quantity());
    }
    return JSON.writeValueAsString(array);
  }

  private static List<StockLine> toLines(String json) {
    List<StockLine> lines = new ArrayList<>();
    for (JsonNode node : JSON.readTree(json)) {
      lines.add(
          new StockLine(
              UUID.fromString(node.path("productId").asText()), node.path("quantity").asInt()));
    }
    return List.copyOf(lines);
  }
}
