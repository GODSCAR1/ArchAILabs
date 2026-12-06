package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

class InventoryCheckoutReservationIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID X = UUID.fromString("33333333-3333-3333-3333-333333333333");

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private InventoryCheckoutKafkaRelay checkoutRelay;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Reserva de checkout viaja por mensajes")
  void should_reserve_and_reply_when_valid_command_travels_by_kafka() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    sendReserve(sagaId, orderId, line(A, 3));

    assertThat(replies(sagaId)).hasSize(1);
    assertThat(InventoryCheckoutKafka.replyType(replies(sagaId).getFirst()))
        .isEqualTo("StockReserved");
    assertThat(available(A)).isEqualTo(7);
    assertThat(reservationState(sagaId)).isEqualTo("ACTIVE");
    assertThat(orderCount()).isZero();
  }

  @Test
  @DisplayName("Reserva de checkout completa")
  void should_reserve_all_lines_when_command_has_several_products() {
    insert(A, 10);
    insert(B, 5);
    UUID sagaId = UUID.randomUUID();

    sendReserve(sagaId, UUID.randomUUID(), line(A, 3), line(B, 2));

    assertThat(available(A)).isEqualTo(7);
    assertThat(available(B)).isEqualTo(3);
    assertThat(replies(sagaId).getFirst()).contains("\"type\":\"StockReserved\"");
    assertThat(orderCount()).isZero();
  }

  @Test
  @DisplayName("Recargar la reserva conserva su resultado")
  void should_reply_without_discounting_again_when_reservation_is_reloaded() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, List.of(new StockLine(A, 3))));

    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, List.of(new StockLine(A, 3))));

    assertThat(available(A)).isEqualTo(7);
    assertThat(stockVersion(A)).isEqualTo(2);
    assertThat(replyCount(sagaId)).isEqualTo(2);
  }

  @Test
  @DisplayName("Checkout sin stock no reserva ninguna línea")
  void should_reject_all_lines_when_any_product_has_not_enough_stock() {
    insert(A, 10);
    insert(B, 1);
    UUID sagaId = UUID.randomUUID();

    sendReserve(sagaId, UUID.randomUUID(), line(A, 3), line(B, 2));

    assertThat(InventoryCheckoutKafka.replyReason(replies(sagaId).getFirst()))
        .isEqualTo("INSUFFICIENT_STOCK");
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(1);
    assertThat(stockOutboxCount()).isZero();
    assertThat(reservationState(sagaId)).isEqualTo("REJECTED");
  }

  @Test
  @DisplayName("Checkout con producto desconocido no reserva")
  void should_reject_when_product_has_no_stock_record() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();

    sendReserve(sagaId, UUID.randomUUID(), line(A, 3), line(X, 1));

    assertThat(InventoryCheckoutKafka.replyReason(replies(sagaId).getFirst()))
        .isEqualTo("UNKNOWN_PRODUCT");
    assertThat(available(A)).isEqualTo(10);
    assertThat(stockOutboxCount()).isZero();
  }

  @Test
  @DisplayName("Producto desconocido prevalece en el checkout")
  void should_prefer_unknown_product_when_lines_are_in_any_order() {
    insert(A, 1);
    UUID sagaId = UUID.randomUUID();

    sendReserve(sagaId, UUID.randomUUID(), line(X, 1), line(A, 3));

    assertThat(InventoryCheckoutKafka.replyReason(replies(sagaId).getFirst()))
        .isEqualTo("UNKNOWN_PRODUCT");
    assertThat(available(A)).isEqualTo(1);
  }

  @Test
  @DisplayName("Reserva duplicada no descuenta otra vez")
  void should_not_discount_again_when_reservation_is_duplicated() {
    insert(A, 10);
    insert(B, 5);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();

    sendReserve(sagaId, orderId, eventId, line(A, 3), line(B, 2));
    sendReserve(sagaId, orderId, eventId, line(A, 3), line(B, 2));
    sendReserve(sagaId, orderId, UUID.randomUUID(), line(B, 2), line(A, 3));

    assertThat(replies(sagaId)).hasSize(3);
    assertThat(replies(sagaId))
        .allSatisfy(
            reply ->
                assertThat(InventoryCheckoutKafka.replyType(reply)).isEqualTo("StockReserved"));
    assertThat(available(A)).isEqualTo(7);
    assertThat(available(B)).isEqualTo(3);
    assertThat(stockVersion(A)).isEqualTo(2L);
    assertThat(stockVersion(B)).isEqualTo(2L);
  }

  @Test
  @DisplayName("Reposición no convierte un rechazo en reserva")
  void should_keep_rejection_when_stock_is_replenished() {
    insert(A, 1);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    sendReserve(sagaId, orderId, line(A, 3));
    jdbc.update("update stock set available = 10 where product_id = ?", A);
    sendReserve(sagaId, orderId, line(A, 3));

    assertThat(replies(sagaId)).hasSize(2);
    assertThat(replies(sagaId))
        .allSatisfy(
            reply ->
                assertThat(InventoryCheckoutKafka.replyReason(reply))
                    .isEqualTo("INSUFFICIENT_STOCK"));
    assertThat(available(A)).isEqualTo(10);
  }

  @Test
  @DisplayName("Cada repetición válida registra otra respuesta")
  void should_register_new_reply_when_valid_command_is_repeated() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    sendReserve(sagaId, orderId, line(A, 2));
    sendReserve(sagaId, orderId, line(A, 2));

    List<Map<String, Object>> replies = replyRows(sagaId);
    assertThat(replies).hasSize(2);
    assertThat(replies.get(0).get("event_id")).isNotEqualTo(replies.get(1).get("event_id"));
    assertThat(available(A)).isEqualTo(8);
  }

  @Test
  @DisplayName("Campos adicionales compatibles no impiden reservar")
  void should_reserve_when_extra_fields_are_present() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    String message =
        """
        {"eventId":"%s","type":"ReserveStock","version":1,"occurredAt":"2026-12-03T10:15:30Z",
         "sagaId":"%s","orderId":"%s","traceId":"traza",
         "payload":{"canal":"web","lines":[{"productId":"%s","quantity":2,"unidad":"ud"}]}}
        """
            .formatted(UUID.randomUUID(), sagaId, UUID.randomUUID(), A);

    send(sagaId, message);

    assertThat(InventoryCheckoutKafka.replyType(replies(sagaId).getFirst()))
        .isEqualTo("StockReserved");
    assertThat(available(A)).isEqualTo(8);
  }

  @Test
  @DisplayName("Comando inválido no cambia reserva ni stock")
  void should_not_change_anything_when_command_is_invalid() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    String message =
        """
        {"eventId":"%s","type":"ReserveStock","version":1,"occurredAt":"2026-12-03T10:15:30Z",
         "sagaId":"%s","orderId":"%s","payload":{"lines":[{"productId":"%s","quantity":0}]}}
        """
            .formatted(UUID.randomUUID(), sagaId, UUID.randomUUID(), A);

    send(sagaId, message);

    assertThat(available(A)).isEqualTo(10);
    assertThat(reservationState(sagaId)).isNull();
    assertThat(replyCount(sagaId)).isZero();
  }

  private void sendReserve(UUID sagaId, UUID orderId, String... lines) {
    sendReserve(sagaId, orderId, UUID.randomUUID(), lines);
  }

  private void sendReserve(UUID sagaId, UUID orderId, UUID eventId, String... lines) {
    send(
        sagaId,
        InventoryCheckoutKafka.reserveStock(
            eventId, sagaId, orderId, InventoryCheckoutKafka.lines(lines)));
  }

  private void send(UUID sagaId, String json) {
    new InventoryCheckoutKafka(kafka.getBootstrapServers()).send(sagaId.toString(), json);
    awaitProjectionConsumers();
    checkoutRelay.publishPending();
  }

  private List<String> replies(UUID sagaId) {
    return new InventoryCheckoutKafka(kafka.getBootstrapServers())
        .replies(sagaId, replyCount(sagaId));
  }

  private int replyCount(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private List<Map<String, Object>> replyRows(UUID sagaId) {
    return jdbc.queryForList(
        """
        select event_id, message::text as message from inventory_checkout_outbox
        where saga_id = ? order by id
        """,
        sagaId);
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

  private static String line(UUID productId, int quantity) {
    return InventoryCheckoutKafka.line(productId, quantity);
  }

  private long stockVersion(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private String reservationState(UUID sagaId) {
    List<String> states =
        jdbc.queryForList(
            "select state from stock_reservation where saga_id = ?", String.class, sagaId);
    return states.isEmpty() ? null : states.getFirst();
  }

  private int stockOutboxCount() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }

  private int orderCount() {
    return jdbc.queryForObject("select count(*) from orders", Integer.class);
  }
}
