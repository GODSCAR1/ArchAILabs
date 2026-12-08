package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.event.InvoiceIssued;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Sobre contractual v1 de las respuestas de Facturación (docs/events.md). */
final class InvoiceReplyMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private InvoiceReplyMapper() {}

  static String toMessage(UUID eventId, Instant occurredAt, InvoiceEvent event) {
    ObjectNode message = JSON.createObjectNode();
    message.put("eventId", eventId.toString());
    message.put("type", type(event));
    message.put("version", 1);
    message.put("occurredAt", occurredAt.toString());
    message.put("sagaId", event.sagaId().toString());
    ObjectNode payload = message.putObject("payload");
    if (event instanceof InvoiceIssued issued) {
      payload.put("invoiceId", issued.invoiceId().toString());
      payload.put("issuedAt", issued.issuedAt().toString());
    }
    return JSON.writeValueAsString(message);
  }

  private static String type(InvoiceEvent event) {
    return switch (event) {
      case InvoiceIssued issued -> "InvoiceIssued";
    };
  }
}
