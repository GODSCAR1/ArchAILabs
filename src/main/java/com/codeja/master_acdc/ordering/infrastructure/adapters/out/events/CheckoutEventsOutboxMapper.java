package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Traduce los pasos del coordinador al sobre de {@code order-checkout-progressed.v1}. */
final class CheckoutEventsOutboxMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private CheckoutEventsOutboxMapper() {}

  static List<CheckoutOutboxRow> rows(
      List<OrderCheckoutProgressed> events, int sagaVersion, int observedOrderVersion) {
    if (sagaVersion < 1 || observedOrderVersion < 1) {
      throw new IllegalArgumentException("Confirmed versions are required");
    }
    var rows = new ArrayList<CheckoutOutboxRow>();
    for (int index = 0; index < events.size(); index++) {
      OrderCheckoutProgressed event = events.get(index);
      rows.add(
          new CheckoutOutboxRow(
              event.orderId(),
              observedOrderVersion,
              "order.checkout-progressed.v1",
              sagaVersion,
              index,
              payload(event, sagaVersion, index),
              event.occurredAt()));
    }
    return List.copyOf(rows);
  }

  /** La identidad se genera una sola vez al insertar y no cambia entre reenvíos. */
  static String message(CheckoutOutboxRow row, UUID eventId) {
    ObjectNode envelope =
        JSON.createObjectNode()
            .put("eventId", eventId.toString())
            .put("type", "OrderCheckoutProgressed")
            .put("version", 1)
            .put("occurredAt", row.occurredAt().toString())
            .put("orderId", row.aggregateId().toString())
            .put("aggregateVersion", row.observedOrderVersion())
            .set("payload", JSON.readTree(row.payload()));
    return envelope.toString();
  }

  private static String payload(OrderCheckoutProgressed event, int sagaVersion, int stepIndex) {
    CheckoutProgress progress = event.progress();
    ObjectNode payload =
        JSON.createObjectNode()
            .put("sagaId", event.sagaId().toString())
            .put("sagaVersion", sagaVersion)
            .put("stepIndex", stepIndex)
            .put("step", event.step().name())
            .put("state", progress.state().name())
            .put("retries", progress.retries());
    progress
        .failure()
        .reason()
        .map(CheckoutFailureReason::name)
        .ifPresent(reason -> payload.put("reason", reason));
    progress
        .failure()
        .step()
        .map(CompensationStep::name)
        .ifPresent(step -> payload.put("compensationStep", step));
    progress.deadline().ifPresent(deadline -> payload.put("deadline", deadline.toString()));
    return payload.toString();
  }

  record CheckoutOutboxRow(
      UUID aggregateId,
      int observedOrderVersion,
      String type,
      int sagaVersion,
      int stepIndex,
      String payload,
      Instant occurredAt) {}
}
