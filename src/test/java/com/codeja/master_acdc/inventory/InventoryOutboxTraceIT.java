package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.port.PublishStockReservationEvents;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class InventoryOutboxTraceIT extends IntegrationTest {
  @Autowired private StockReservationRepository stock;
  @Autowired private StockProjection projection;
  @Autowired private PublishStockReservationEvents replies;
  @Autowired private Tracer tracer;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_trace_context_when_balance_reconciliation_and_reply_are_written() {
    UUID product = stock(7);

    Span span = tracer.nextSpan().name("inventory-write").start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      new TransactionTemplate(manager).executeWithoutResult(status -> write(product));
    } finally {
      span.end();
    }

    String prefix = "00-" + span.context().traceId() + "-";
    assertThat(traceparents(product, "inventory_stock_outbox"))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
    assertThat(traceparents(product, "inventory_checkout_outbox"))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
  }

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_keep_nothing_publishable_when_context_and_message_roll_back() {
    UUID product = stock(7);
    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              Span span = tracer.nextSpan().name("inventory-rollback").start();
              try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
                write(product);
              } finally {
                span.end();
              }
              status.setRollbackOnly();
            });

    assertThat(count(product)).isZero();
    assertThat(repliesCount()).isZero();
  }

  @Test
  @DisplayName("Mensajes anteriores siguen publicándose")
  void should_store_null_context_when_there_is_no_span() {
    UUID product = stock(7);

    new TransactionTemplate(manager).executeWithoutResult(status -> write(product));
    assertThat(traceparents(product, "inventory_stock_outbox")).isNotEmpty().containsOnlyNulls();
    assertThat(traceparents(product, "inventory_checkout_outbox")).isNotEmpty().containsOnlyNulls();
  }

  private void write(UUID product) {
    stock.save(new StockBalance(product, 5));
    projection.publish(List.of(product));
    replies.publish(List.of(new StockReserved(UUID.randomUUID())));
  }

  private UUID stock(int available) {
    UUID product = UUID.randomUUID();
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        product,
        available);
    return product;
  }

  private List<String> traceparents(UUID product, String table) {
    if ("inventory_stock_outbox".equals(table)) {
      return jdbc.queryForList(
          "select traceparent from inventory_stock_outbox where product_id = ?",
          String.class,
          product);
    }
    return jdbc.queryForList("select traceparent from inventory_checkout_outbox", String.class);
  }

  private long count(UUID product) {
    return jdbc.queryForObject(
        "select count(*) from inventory_stock_outbox where product_id = ?", Long.class, product);
  }

  private long repliesCount() {
    return jdbc.queryForObject("select count(*) from inventory_checkout_outbox", Long.class);
  }
}
