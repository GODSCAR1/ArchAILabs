package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockRejectionReason;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class InventoryCheckoutCompensationIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private ReleaseCheckoutStockUseCase release;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Compensación normal devuelve las unidades")
  void should_return_units_when_active_reservation_is_released() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));

    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(replyTypes(sagaId)).containsExactly("StockReserved", "StockReleased");
    assertThat(stockEventCount()).isEqualTo(2);
    assertThat(orderCount()).isZero();
  }

  @Test
  @DisplayName("Compensación duplicada responde sin sumar")
  void should_reply_without_adding_units_when_release_is_repeated() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));
    long version = version(A);

    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));

    assertThat(available(A)).isEqualTo(10);
    assertThat(version(A)).isEqualTo(version);
    assertThat(replyTypes(sagaId))
        .containsExactly("StockReserved", "StockReleased", "StockReleased");
    assertThat(stockEventCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("Compensación antes de la acción deja marca")
  void should_leave_mark_when_release_arrives_before_reservation() {
    UUID sagaId = UUID.randomUUID();

    StockReleased reply =
        (StockReleased) release.release(new ReleaseCheckoutStockCommand(sagaId, UUID.randomUUID()));

    assertThat(reply.sagaId()).isEqualTo(sagaId);
    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(cancelledBeforeCreation(sagaId)).isTrue();
    assertThat(replyTypes(sagaId)).containsExactly("StockReleased");
    assertThat(stockEventCount()).isZero();
  }

  @Test
  @DisplayName("Acción tardía después de compensación anticipada no reserva")
  void should_reject_late_reservation_when_early_compensation_exists() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));

    StockRejected first =
        (StockRejected)
            reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
    StockRejected repeated =
        (StockRejected)
            reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));

    assertThat(first.reason()).isEqualTo(StockRejectionReason.RESERVATION_CANCELLED);
    assertThat(repeated.reason()).isEqualTo(StockRejectionReason.RESERVATION_CANCELLED);
    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(cancelledBeforeCreation(sagaId)).isTrue();
    assertThat(stockEventCount()).isZero();
  }

  @Test
  @DisplayName("Compensación de reserva rechazada no suma stock")
  void should_not_add_stock_when_rejected_reservation_is_released() {
    insert(A, 1);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));

    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));

    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(available(A)).isEqualTo(1);
    assertThat(replyTypes(sagaId)).containsExactly("StockRejected", "StockReleased");
    assertThat(stockEventCount()).isZero();
  }

  @Test
  @DisplayName("Reserva tardía tras liberación conserva éxito histórico")
  void should_reply_with_historical_success_when_reservation_arrives_after_release() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));
    long version = version(A);

    StockReserved late =
        (StockReserved)
            reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));

    assertThat(late.sagaId()).isEqualTo(sagaId);
    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(version(A)).isEqualTo(version);
    assertThat(replyTypes(sagaId))
        .containsExactly("StockReserved", "StockReleased", "StockReserved");
  }

  @Test
  @DisplayName("Reserva tardía tras rechazo liberado conserva motivo")
  void should_keep_rejection_reason_when_rejected_reservation_arrives_after_release() {
    insert(A, 1);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));

    StockRejected late =
        (StockRejected)
            reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));

    assertThat(late.reason()).isEqualTo(StockRejectionReason.INSUFFICIENT_STOCK);
    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(available(A)).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(Compensation.class)
  @DisplayName("Compensación duplicada o anterior a su acción")
  void should_preserve_compensated_effect_when_compensation_is_normal_duplicated_or_early(
      Compensation compensation) {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    Runnable scenario =
        switch (compensation) {
          case NORMAL ->
              () -> {
                reserve(sagaId, orderId);
                releaseOne(sagaId, orderId);
              };
          case DUPLICATED ->
              () -> {
                reserve(sagaId, orderId);
                releaseOne(sagaId, orderId);
                releaseOne(sagaId, orderId);
              };
          case EARLY -> () -> releaseOne(sagaId, orderId);
          case LATE_ACTION ->
              () -> {
                releaseOne(sagaId, orderId);
                reserve(sagaId, orderId);
              };
        };
    scenario.run();

    assertThat(state(sagaId)).isEqualTo("RELEASED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(replyTypes(sagaId)).hasSize(compensation.replies);
    assertThat(stockEventCount()).isEqualTo(compensation.stockEvents);
    assertThat(cancelledBeforeCreation(sagaId))
        .isEqualTo(compensation == Compensation.EARLY || compensation == Compensation.LATE_ACTION);
  }

  private enum Compensation {
    NORMAL(2, 2),
    DUPLICATED(3, 2),
    EARLY(1, 0),
    LATE_ACTION(2, 0);

    private final int replies;
    private final int stockEvents;

    Compensation(int replies, int stockEvents) {
      this.replies = replies;
      this.stockEvents = stockEvents;
    }
  }

  private void reserve(UUID sagaId, UUID orderId) {
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));
  }

  private void releaseOne(UUID sagaId, UUID orderId) {
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));
  }

  private static List<StockLine> lines(UUID productId, int quantity) {
    return List.of(new StockLine(productId, quantity));
  }

  private void insert(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  private int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  private long version(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private String state(UUID sagaId) {
    return jdbc.queryForObject(
        "select state from stock_reservation where saga_id = ?", String.class, sagaId);
  }

  private boolean cancelledBeforeCreation(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select cancelled_before_creation from stock_reservation where saga_id = ?",
            Boolean.class,
            sagaId));
  }

  private List<String> replyTypes(UUID sagaId) {
    return jdbc
        .queryForList(
            "select message::text from inventory_checkout_outbox where saga_id = ? order by id",
            String.class,
            sagaId)
        .stream()
        .map(InventoryCheckoutKafka::replyType)
        .toList();
  }

  private int stockEventCount() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }

  private int orderCount() {
    return jdbc.queryForObject("select count(*) from orders", Integer.class);
  }
}
