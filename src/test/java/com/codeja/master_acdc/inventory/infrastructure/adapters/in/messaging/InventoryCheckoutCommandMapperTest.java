package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.inventory.application.port.CheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InventoryCheckoutCommandMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID EVENT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID A = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final UUID B = UUID.fromString("55555555-5555-5555-5555-555555555555");
  private static final String AT = "2026-12-03T10:15:30Z";

  @Test
  @DisplayName("ReserveStock válido se traduce con sus líneas")
  void should_map_reservation_when_message_is_valid() {
    CheckoutStockCommand command =
        InventoryCheckoutCommandMapper.toCommand(SAGA.toString(), reserve());

    assertThat(command).isInstanceOf(ReserveCheckoutStockCommand.class);
    ReserveCheckoutStockCommand reservation = (ReserveCheckoutStockCommand) command;
    assertThat(reservation.sagaId()).isEqualTo(SAGA);
    assertThat(reservation.orderId()).isEqualTo(ORDER);
    assertThat(reservation.lines()).containsExactly(new StockLine(A, 3), new StockLine(B, 2));
  }

  @Test
  @DisplayName("ReleaseStock válido no necesita líneas")
  void should_map_release_when_message_is_valid() {
    CheckoutStockCommand command =
        InventoryCheckoutCommandMapper.toCommand(
            SAGA.toString(), builder().type("ReleaseStock").payload(null).build());

    assertThat(command).isEqualTo(new ReleaseCheckoutStockCommand(SAGA, ORDER));
  }

  @Test
  @DisplayName("Comando inválido no cambia reserva ni stock")
  void should_reject_command_when_required_field_is_missing() {
    assertThatThrownBy(() -> InventoryCheckoutCommandMapper.toCommand(SAGA.toString(), null))
        .isInstanceOf(InventoryCheckoutCommandRejectedException.class);
    reject(builder().eventId(null));
    reject(builder().type(null));
    reject(builder().version(null));
    reject(builder().version(2));
    reject(builder().occurredAt(null));
    reject(builder().occurredAt("2026-12-03 10:15"));
    reject(builder().sagaId(null));
    reject(builder().orderId(null));
    reject(builder().payload(null));
    reject(builder().type("Unknown"));
  }

  @Test
  @DisplayName("La clave debe coincidir con el sagaId")
  void should_reject_command_when_key_differs_from_saga() {
    InventoryCheckoutMessage message = reserve();

    assertThatThrownBy(
            () -> InventoryCheckoutCommandMapper.toCommand(UUID.randomUUID().toString(), message))
        .isInstanceOf(InventoryCheckoutCommandRejectedException.class);
    assertThatThrownBy(() -> InventoryCheckoutCommandMapper.toCommand(null, message))
        .isInstanceOf(InventoryCheckoutCommandRejectedException.class);
  }

  @Test
  @DisplayName("Líneas vacías, repetidas o con cantidad inválida se rechazan")
  void should_reject_command_when_lines_are_invalid() {
    reject(builder().payload(null));
    reject(builder().payload(new InventoryCheckoutMessage.Payload(null)));
    reject(builder().payload(new InventoryCheckoutMessage.Payload(List.of())));
    reject(builder().payload(payload(line(A, 0))));
    reject(builder().payload(payload(line(A, 1), line(A, 2))));
    reject(builder().payload(payload(new InventoryCheckoutMessage.Line(null, 1))));
    reject(builder().payload(payload(new InventoryCheckoutMessage.Line(A, null))));
  }

  @Test
  @DisplayName("Cantidad máxima del contrato se admite")
  void should_accept_maximum_quantity_when_line_is_valid() {
    CheckoutStockCommand command =
        InventoryCheckoutCommandMapper.toCommand(
            SAGA.toString(), builder().payload(payload(line(A, Integer.MAX_VALUE))).build());

    assertThat(((ReserveCheckoutStockCommand) command).lines())
        .containsExactly(new StockLine(A, Integer.MAX_VALUE));
  }

  @Test
  @DisplayName("Campos adicionales compatibles no impiden reservar")
  void should_ignore_additional_fields_when_reserving() {
    CheckoutStockCommand command =
        InventoryCheckoutCommandMapper.toCommand(
            SAGA.toString(), builder().payload(payload(line(A, 3), line(B, 2))).build());

    assertThat(((ReserveCheckoutStockCommand) command).lines())
        .containsExactly(new StockLine(A, 3), new StockLine(B, 2));
  }

  private static void reject(Builder builder) {
    assertThatThrownBy(
            () -> InventoryCheckoutCommandMapper.toCommand(SAGA.toString(), builder.build()))
        .isInstanceOf(InventoryCheckoutCommandRejectedException.class);
  }

  private static InventoryCheckoutMessage reserve() {
    return builder().payload(payload(line(A, 3), line(B, 2))).build();
  }

  private static Builder builder() {
    return new Builder();
  }

  private static InventoryCheckoutMessage.Payload payload(InventoryCheckoutMessage.Line... lines) {
    return new InventoryCheckoutMessage.Payload(List.of(lines));
  }

  private static InventoryCheckoutMessage.Line line(UUID productId, Integer quantity) {
    return new InventoryCheckoutMessage.Line(productId, quantity);
  }

  private static final class Builder {
    private UUID eventId = EVENT;
    private String type = "ReserveStock";
    private Integer version = 1;
    private String occurredAt = AT;
    private UUID sagaId = SAGA;
    private UUID orderId = ORDER;
    private InventoryCheckoutMessage.Payload payload =
        new InventoryCheckoutMessage.Payload(List.of(line(A, 3), line(B, 2)));

    Builder eventId(UUID value) {
      this.eventId = value;
      return this;
    }

    Builder type(String value) {
      this.type = value;
      return this;
    }

    Builder version(Integer value) {
      this.version = value;
      return this;
    }

    Builder occurredAt(String value) {
      this.occurredAt = value;
      return this;
    }

    Builder sagaId(UUID value) {
      this.sagaId = value;
      return this;
    }

    Builder orderId(UUID value) {
      this.orderId = value;
      return this;
    }

    Builder payload(InventoryCheckoutMessage.Payload value) {
      this.payload = value;
      return this;
    }

    InventoryCheckoutMessage build() {
      return new InventoryCheckoutMessage(
          eventId, type, version, occurredAt, sagaId, orderId, payload);
    }
  }
}
