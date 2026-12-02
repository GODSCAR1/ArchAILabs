package com.codeja.master_acdc.ordering;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection.OrderProjectionProcessorAdapter;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

public abstract class OrderProjectionTestSupport extends IntegrationTest {
  protected static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
  protected static final JsonMapper JSON = JsonMapper.builder().build();
  protected final UUID id = UUID.randomUUID();
  protected final UUID customer = UUID.randomUUID();
  protected final UUID product = UUID.randomUUID();
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected MongoTemplate mongo;
  @Autowired protected ProjectOrderSummary summaries;
  @Autowired protected ProjectOrderDetail details;
  @Autowired protected PlatformTransactionManager manager;

  protected void seedPlaced() {
    jdbc.update("insert into customers(id,name) values (?, 'Ana')", customer);
    jdbc.update("insert into orders(id,customer_id,status) values (?, ?, 'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?, ?, 3)", id, product);
    jdbc.update("insert into stock(product_id,available) values (?, 7)", product);
    OrderReadModelFixtures.capture(jdbc, Map.of(product, "Producto"));
  }

  protected long transition(String type, int version, String from, String to) {
    var payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", id.toString())
            .put("aggregateVersion", version)
            .put("occurredAt", AT.plusSeconds(version).toString())
            .put("fromStatus", from)
            .put("toStatus", to);
    return append(type, version, JSON.writeValueAsString(payload));
  }

  protected long append(String type, int version, String payload) {
    return jdbc.queryForObject(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, created_at)
        values (?, ?, ?, ?::jsonb, ?, now() - interval '3 seconds') returning id
        """,
        Long.class,
        id,
        version,
        type,
        payload,
        Timestamp.from(AT.plusSeconds(version)));
  }

  protected void process(String name, Consumer<OrderProjectionEvent> projector, int size) {
    var processor =
        new OrderProjectionProcessorAdapter(
            jdbc, projector, Clock.fixed(AT, ZoneOffset.UTC), name, size);
    new TransactionTemplate(manager).executeWithoutResult(status -> processor.process());
  }

  protected long checkpoint(String name) {
    return jdbc.queryForObject(
        "select last_event_id from projection_checkpoint where projection_name = ?",
        Long.class,
        name);
  }
}
