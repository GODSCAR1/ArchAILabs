package com.codeja.master_acdc.ordering;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Eventos explícitos para fixtures SQL legados; solo preparación, nunca desde código productivo.
 */
public final class OrderReadModelFixtures {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

  private OrderReadModelFixtures() {}

  public static void capture(JdbcTemplate jdbc, Map<UUID, String> names) {
    var orders =
        jdbc.queryForList(
            """
            select o.id, o.customer_id, o.status, c.name from orders o
            left join customers c on c.id = o.customer_id
            where not exists (select 1 from outbox_event e where e.aggregate_id = o.id
            and e.event_type in ('order.placed.v1', 'order.imported.v1')) order by o.id
            """);
    for (var order : orders) {
      captureOrder(jdbc, order, names);
    }
  }

  private static void captureOrder(
      JdbcTemplate jdbc, Map<String, Object> order, Map<UUID, String> names) {
    UUID id = (UUID) order.get("id");
    var lines =
        jdbc.queryForList(
            """
            select product_id, quantity from order_lines where order_id = ? order by product_id
            """,
            id);
    boolean imported = names.isEmpty() || lines.isEmpty();
    String type = imported ? "order.imported.v1" : "order.placed.v1";
    var payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", id.toString())
            .put("aggregateVersion", 1)
            .put("occurredAt", AT.toString())
            .put("customerId", order.get("customer_id").toString())
            .put("customerName", (String) order.get("name"));
    if (imported) {
      payload.putNull("placedAt").put("status", (String) order.get("status"));
    } else {
      payload.put("placedAt", AT.toString());
    }
    var captured = payload.putArray("lines");
    lines.forEach(
        line ->
            captured
                .addObject()
                .put("productId", line.get("product_id").toString())
                .put("quantity", (Integer) line.get("quantity"))
                .put("productName", imported ? null : names.get((UUID) line.get("product_id"))));
    append(jdbc, id, 1, type, JSON.writeValueAsString(payload));
    if (!imported && !"PENDING".equals(order.get("status"))) {
      transition(jdbc, id, (String) order.get("status"));
    }
  }

  private static void transition(JdbcTemplate jdbc, UUID id, String status) {
    String type =
        switch (status) {
          case "PAYING" -> "order.payment-started.v1";
          case "PAID" -> "order.confirmed.v1";
          case "CANCELLED" -> "order.cancelled.v1";
          case "REFUNDED" -> "order.refunded.v1";
          default ->
              throw new IllegalArgumentException("Fixture status requires an imported snapshot");
        };
    var payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", id.toString())
            .put("aggregateVersion", 2)
            .put("occurredAt", AT.toString())
            .put("fromStatus", "PENDING")
            .put("toStatus", status);
    append(jdbc, id, 2, type, JSON.writeValueAsString(payload));
  }

  private static void append(JdbcTemplate jdbc, UUID id, int version, String type, String payload) {
    jdbc.update(
        """
        insert into outbox_event (aggregate_id, aggregate_version, event_type, payload, occurred_at, created_at)
        values (?, ?, ?, ?::jsonb, ?, now() - interval '3 seconds')
        """,
        id,
        version,
        type,
        payload,
        Timestamp.from(AT));
  }
}
