package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Vista de soporte: consistencia eventual, sin datos de escritura ni identidad de SAGA viva. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record OrderSupportResponse(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) OrderStatus status,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<HistoryEntry> history,
    @Schema(
            nullable = true,
            description =
                "Último progreso proyectado; null significa ausencia de información proyectada")
        Saga saga) {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record HistoryEntry(
      @Schema(nullable = true, description = "Ausente en entradas anteriores al productor")
          UUID eventId,
      @Schema(nullable = true) String type,
      Instant occurredAt,
      @Schema(nullable = true, description = "Presente solo en entradas legadas") Boolean legacy,
      @Schema(nullable = true, description = "Estado de una entrada legada") String status,
      @Schema(nullable = true) Checkout checkout,
      @Schema(nullable = true) Rejection rejection) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Checkout(
      UUID sagaId,
      int sagaVersion,
      int stepIndex,
      String step,
      String state,
      int retries,
      String reason,
      String compensationStep,
      Instant deadline) {}

  record Rejection(String reason) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Saga(
      UUID sagaId,
      int sagaVersion,
      String state,
      int retries,
      String reason,
      String compensationStep,
      Instant deadline) {}
}
