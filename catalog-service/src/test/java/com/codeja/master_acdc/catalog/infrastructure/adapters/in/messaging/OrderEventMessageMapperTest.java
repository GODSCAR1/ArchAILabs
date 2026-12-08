package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.SalesAction;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventMessage.Line;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventMessage.Payload;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderEventMessageMapperTest {
  private static final UUID EVENT_ID = UUID.fromString("0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55");
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final UUID PRODUCT_ID = UUID.fromString("a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d");
  private static final UUID OTHER_PRODUCT_ID =
      UUID.fromString("b2c3d4e5-f6a7-4b8c-9d0e-1f2a3b4c5d6e");

  @Test
  @DisplayName("La creación incrementa las unidades reservadas")
  void should_map_reserve_when_order_placed_arrives() {
    Optional<ProjectOrderEventCommand> command = map(message("OrderPlaced", 1, null));

    assertThat(command)
        .contains(
            new ProjectOrderEventCommand(
                SalesAction.RESERVE,
                EVENT_ID,
                OCCURRED_AT,
                List.of(
                    new ProjectOrderEventCommand.Line(PRODUCT_ID, 2),
                    new ProjectOrderEventCommand.Line(OTHER_PRODUCT_ID, 1))));
  }

  @Test
  @DisplayName("La confirmación convierte la reserva en venta")
  void should_map_sell_when_order_confirmed_arrives() {
    Optional<ProjectOrderEventCommand> command = map(message("OrderConfirmed", 1, "PAYING"));

    assertThat(command)
        .get()
        .extracting(ProjectOrderEventCommand::action)
        .isEqualTo(SalesAction.SELL);
    assertThat(command.get().lines())
        .containsExactly(
            new ProjectOrderEventCommand.Line(PRODUCT_ID, 2),
            new ProjectOrderEventCommand.Line(OTHER_PRODUCT_ID, 1));
  }

  @Test
  @DisplayName("Cancelación antes de pagar libera la reserva")
  void should_map_release_when_cancelled_before_paying() {
    assertThat(map(message("OrderCancelled", 1, "PENDING")))
        .get()
        .extracting(ProjectOrderEventCommand::action)
        .isEqualTo(SalesAction.RELEASE);
    assertThat(map(message("OrderCancelled", 1, "PAYING")))
        .get()
        .extracting(ProjectOrderEventCommand::action)
        .isEqualTo(SalesAction.RELEASE);
  }

  @Test
  @DisplayName("Cancelación tras pagar revierte la venta")
  void should_map_revert_when_cancelled_after_payment() {
    assertThat(map(message("OrderCancelled", 1, "PAID")))
        .get()
        .extracting(ProjectOrderEventCommand::action)
        .isEqualTo(SalesAction.REVERT);
  }

  @Test
  @DisplayName("Cancelación con estado previo no soportado es un fallo permanente")
  void should_reject_when_cancellation_previous_status_is_not_supported() {
    assertThatThrownBy(() -> map(message("OrderCancelled", 1, "SHIPPED")))
        .isInstanceOf(OrderEventRejectedException.class);
  }

  @Test
  @DisplayName("Los eventos de pago no cambian la vista")
  void should_ignore_when_payment_event_arrives() {
    assertThat(map(message("OrderPaymentStarted", 1, "PENDING"))).isEmpty();
    assertThat(map(message("OrderPaymentAbandoned", 1, "PAYING"))).isEmpty();
  }

  @Test
  @DisplayName("El reembolso revierte la venta")
  void should_map_revert_when_order_refunded_arrives() {
    for (String fromStatus : List.of("PAID", "SHIPPED")) {
      Optional<ProjectOrderEventCommand> command = map(message("OrderRefunded", 1, fromStatus));
      assertThat(command)
          .get()
          .extracting(ProjectOrderEventCommand::action)
          .isEqualTo(SalesAction.REVERT);
      assertThat(command.get().lines())
          .containsExactly(
              new ProjectOrderEventCommand.Line(PRODUCT_ID, 2),
              new ProjectOrderEventCommand.Line(OTHER_PRODUCT_ID, 1));
    }
  }

  @Test
  @DisplayName("El rechazo libera la reserva de la vista")
  void should_map_release_when_order_rejected_arrives() {
    Optional<ProjectOrderEventCommand> command = map(message("OrderRejected", 1, "PENDING"));

    assertThat(command)
        .get()
        .extracting(ProjectOrderEventCommand::action)
        .isEqualTo(SalesAction.RELEASE);
    assertThat(command.get().lines())
        .containsExactly(
            new ProjectOrderEventCommand.Line(PRODUCT_ID, 2),
            new ProjectOrderEventCommand.Line(OTHER_PRODUCT_ID, 1));
  }

  @Test
  @DisplayName("Un tipo desconocido no cambia la vista")
  void should_ignore_when_event_type_is_unknown() {
    assertThat(map(message("OrderImported", 1, null))).isEmpty();
  }

  @Test
  @DisplayName("Versión de contrato distinta de 1 va al topic de fallos sin reintentos")
  void should_reject_when_contract_version_is_not_one() {
    assertThatThrownBy(() -> map(message("OrderPlaced", 99, null)))
        .isInstanceOf(OrderEventRejectedException.class);
  }

  @Test
  @DisplayName("Catálogo acepta e ignora el progreso v2")
  void should_ignore_progress_when_contract_version_is_two() {
    OrderEventMessage progress =
        new OrderEventMessage(
            EVENT_ID,
            "OrderCheckoutProgressed",
            2,
            OCCURRED_AT,
            UUID.randomUUID(),
            2,
            new Payload(null, "PAID", List.of()));

    assertThat(map(progress)).isEmpty();
  }

  @Test
  @DisplayName("Versión de contrato distinta de 1 va al topic de fallos sin reintentos")
  void should_reject_lifecycle_when_contract_version_is_two() {
    assertThatThrownBy(() -> map(message("OrderConfirmed", 2, null)))
        .isInstanceOf(OrderEventRejectedException.class);
  }

  @Test
  @DisplayName("Un evento sin payload es un fallo permanente")
  void should_reject_when_payload_is_missing() {
    OrderEventMessage message =
        new OrderEventMessage(EVENT_ID, "OrderPlaced", 1, OCCURRED_AT, UUID.randomUUID(), 1, null);

    assertThatThrownBy(() -> map(message)).isInstanceOf(OrderEventRejectedException.class);
  }

  private Optional<ProjectOrderEventCommand> map(OrderEventMessage message) {
    return OrderEventMessageMapper.toCommand(message);
  }

  private OrderEventMessage message(String type, int version, String fromStatus) {
    return new OrderEventMessage(
        EVENT_ID,
        type,
        version,
        OCCURRED_AT,
        UUID.randomUUID(),
        version,
        new Payload(
            fromStatus,
            "CANCELLED",
            List.of(new Line(PRODUCT_ID, 2), new Line(OTHER_PRODUCT_ID, 1))));
  }
}
