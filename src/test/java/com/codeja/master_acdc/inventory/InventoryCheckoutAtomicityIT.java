package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class InventoryCheckoutAtomicityIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private ReleaseCheckoutStockUseCase release;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Fallo al registrar respuesta revierte la operación")
  void should_rollback_reservation_when_reply_record_fails() {
    insert(A, 10, 3);
    fail("inventory_checkout_outbox", "fail_checkout_reply");

    try {
      assertThatThrownBy(this::reserveOne).isInstanceOf(DataIntegrityViolationException.class);
      assertThat(state()).isNull();
      assertThat(stock()).containsExactly(Map.of("available", 10, "stock_version", 3L));
      assertThat(stockEvents()).isZero();
      assertThat(replies()).isZero();
      assertThat(orders()).isZero();
    } finally {
      drop("inventory_checkout_outbox", "fail_checkout_reply");
    }
  }

  @Test
  @DisplayName("Fallo al registrar respuesta revierte la operación")
  void should_rollback_release_when_reply_record_fails() {
    insert(A, 10, 3);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines()));
    fail("inventory_checkout_outbox", "fail_checkout_reply");

    try {
      assertThatThrownBy(() -> release.release(new ReleaseCheckoutStockCommand(sagaId, orderId)))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(state()).isEqualTo("ACTIVE");
      assertThat(stock()).containsExactly(Map.of("available", 7, "stock_version", 4L));
      assertThat(stockEvents()).isEqualTo(1);
      assertThat(replies()).isEqualTo(1);
      assertThat(orders()).isZero();
    } finally {
      drop("inventory_checkout_outbox", "fail_checkout_reply");
    }
  }

  @Test
  @DisplayName("Fallo de evento de saldo revierte el checkout")
  void should_rollback_reservation_when_stock_event_record_fails() {
    insert(A, 10, 3);
    fail("inventory_stock_outbox", "fail_stock_event");

    try {
      assertThatThrownBy(this::reserveOne).isInstanceOf(DataIntegrityViolationException.class);
      assertThat(state()).isNull();
      assertThat(stock()).containsExactly(Map.of("available", 10, "stock_version", 3L));
      assertThat(stockEvents()).isZero();
      assertThat(replies()).isZero();
      assertThat(orders()).isZero();
    } finally {
      drop("inventory_stock_outbox", "fail_stock_event");
    }
  }

  @Test
  @DisplayName("Fallo de evento de saldo revierte el checkout")
  void should_rollback_release_when_stock_event_record_fails() {
    insert(A, 10, 3);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines()));
    fail("inventory_stock_outbox", "fail_stock_event");

    try {
      assertThatThrownBy(() -> release.release(new ReleaseCheckoutStockCommand(sagaId, orderId)))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(state()).isEqualTo("ACTIVE");
      assertThat(stock()).containsExactly(Map.of("available", 7, "stock_version", 4L));
      assertThat(stockEvents()).isEqualTo(1);
      assertThat(replies()).isEqualTo(1);
      assertThat(orders()).isZero();
    } finally {
      drop("inventory_stock_outbox", "fail_stock_event");
    }
  }

  private void reserveOne() {
    reserve.reserve(new ReserveCheckoutStockCommand(UUID.randomUUID(), UUID.randomUUID(), lines()));
  }

  private static List<StockLine> lines() {
    return List.of(new StockLine(A, 3));
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private void fail(String table, String constraint) {
    jdbc.execute(
        "alter table " + table + " add constraint " + constraint + " check (false) not valid");
  }

  private void drop(String table, String constraint) {
    jdbc.execute("alter table " + table + " drop constraint if exists " + constraint);
  }

  private String state() {
    List<String> states = jdbc.queryForList("select state from stock_reservation", String.class);
    return states.isEmpty() ? null : states.getFirst();
  }

  private List<Map<String, Object>> stock() {
    return jdbc.queryForList(
        "select available, stock_version from stock where product_id = ? order by product_id", A);
  }

  private int stockEvents() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }

  private int replies() {
    return jdbc.queryForObject("select count(*) from inventory_checkout_outbox", Integer.class);
  }

  private int orders() {
    return jdbc.queryForObject("select count(*) from orders", Integer.class);
  }
}
