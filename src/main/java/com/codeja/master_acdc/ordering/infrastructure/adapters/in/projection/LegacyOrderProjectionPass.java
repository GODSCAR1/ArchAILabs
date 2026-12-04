package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Pasada legada: proyecta solo las filas del historial fuera del topic ({@code message IS NULL}).
 * Sin estado: pagina por {@code id} dentro de la ejecución y no persiste progreso ni fallos.
 */
public final class LegacyOrderProjectionPass {
  private static final Logger LOG = LoggerFactory.getLogger(LegacyOrderProjectionPass.class);
  private static final int PAGE_SIZE = 100;

  private final JdbcTemplate jdbc;
  private final ProjectOrderSummary summaries;
  private final ProjectOrderDetail details;
  private final ProjectDailySales dailySales;

  public LegacyOrderProjectionPass(
      JdbcTemplate jdbc,
      ProjectOrderSummary summaries,
      ProjectOrderDetail details,
      ProjectDailySales dailySales) {
    this.jdbc = jdbc;
    this.summaries = summaries;
    this.details = details;
    this.dailySales = dailySales;
  }

  public int run() {
    int rejected = 0;
    long lastId = 0;
    while (true) {
      List<Row> page = page(lastId);
      if (page.isEmpty()) {
        return rejected;
      }
      for (Row row : page) {
        lastId = row.id();
        rejected += apply(row.envelope());
      }
    }
  }

  private List<Row> page(long lastId) {
    return jdbc.query(
        """
        select id, aggregate_id, aggregate_version, event_type, payload::text, occurred_at
        from outbox_event where message is null and id > ? order by id limit ?
        """,
        (row, index) ->
            new Row(
                row.getLong("id"),
                new OrderProjectionEnvelope(
                    row.getObject("aggregate_id", UUID.class),
                    row.getInt("aggregate_version"),
                    row.getString("event_type"),
                    row.getString("payload"),
                    row.getTimestamp("occurred_at").toInstant())),
        lastId,
        PAGE_SIZE);
  }

  private int apply(OrderProjectionEnvelope envelope) {
    OrderProjectionEvent event;
    try {
      event = OrderProjectionPayloadMapper.fromEnvelope(envelope);
    } catch (IllegalArgumentException invalidPayload) {
      logRejected(envelope, "payload", "invalid-event-payload");
      return 1;
    }
    int rejected = 0;
    rejected += project(envelope, "summary", event, summaries::project);
    rejected += project(envelope, "detail", event, details::project);
    rejected += project(envelope, "daily-sales", event, dailySales::project);
    return rejected;
  }

  private static int project(
      OrderProjectionEnvelope envelope,
      String projection,
      OrderProjectionEvent event,
      Consumer<OrderProjectionEvent> projector) {
    try {
      projector.accept(event);
      return 0;
    } catch (OrderProjectionRejectedException rejected) {
      logRejected(envelope, projection, rejected.code());
      return 1;
    }
  }

  private static void logRejected(
      OrderProjectionEnvelope envelope, String projection, String code) {
    LOG.warn(
        "Legacy {} projection rejected order {} version {} type {}: {}",
        projection,
        envelope.orderId(),
        envelope.version(),
        envelope.type(),
        code);
  }

  private record Row(long id, OrderProjectionEnvelope envelope) {}
}
