package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BillingCommandMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID EVENT = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final String AT = "2026-12-08T10:00:00Z";

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_map_command_when_message_is_valid() {
    IssueInvoiceCommand command =
        BillingCommandMapper.toCommand(SAGA.toString(), command("25.30", "COP"));

    assertThat(command.sagaId()).isEqualTo(SAGA);
    assertThat(command.orderId()).isEqualTo(ORDER);
    assertThat(command.total()).isEqualByComparingTo("25.30");
    assertThat(command.currency()).isEqualTo("COP");
  }

  @Test
  @DisplayName("Contratos de factura conservan correlación e importe")
  void should_accept_contract_amounts_when_message_is_valid() {
    for (String total : java.util.List.of("0", "25.3000", "99999999999999999.99")) {
      IssueInvoiceCommand command =
          BillingCommandMapper.toCommand(SAGA.toString(), command(total, "COP"));
      assertThat(command.total()).as(total).isEqualByComparingTo(total);
    }
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_reject_command_when_envelope_field_is_missing() {
    assertThatThrownBy(() -> BillingCommandMapper.toCommand(SAGA.toString(), null))
        .isInstanceOf(BillingCommandRejectedException.class);
    reject(builder().eventId(null));
    reject(builder().type(null));
    reject(builder().type("InvoiceIssued"));
    reject(builder().version(null));
    reject(builder().version(2));
    reject(builder().occurredAt(null));
    reject(builder().occurredAt("2026-12-08 10:00"));
    reject(builder().sagaId(null));
    reject(builder().orderId(null));
    reject(builder().payload(null));
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_reject_command_when_key_differs_from_saga() {
    assertThatThrownBy(
            () ->
                BillingCommandMapper.toCommand(
                    UUID.randomUUID().toString(), command("25.30", "COP")))
        .isInstanceOf(BillingCommandRejectedException.class);
    assertThatThrownBy(() -> BillingCommandMapper.toCommand(null, command("25.30", "COP")))
        .isInstanceOf(BillingCommandRejectedException.class);
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_reject_command_when_amount_or_currency_is_outside_contract() {
    reject(builder().payload(payload(new BigDecimal("-1"), "COP")));
    reject(builder().payload(payload(new BigDecimal("25.301"), "COP")));
    reject(builder().payload(payload(new BigDecimal("100000000000000000"), "COP")));
    reject(builder().payload(payload(null, "COP")));
    reject(builder().payload(payload(new BigDecimal("25.30"), null)));
    reject(builder().payload(payload(new BigDecimal("25.30"), "eur")));
    reject(builder().payload(payload(new BigDecimal("25.30"), "EURO")));
  }

  @Test
  @DisplayName("Mensaje de factura inválido no produce efectos")
  void should_ignore_additional_fields_when_message_is_valid() {
    IssueInvoiceCommand command =
        BillingCommandMapper.toCommand(
            SAGA.toString(), builder().payload(payload(new BigDecimal("25.30"), "COP")).build());

    assertThat(command.total()).isEqualByComparingTo("25.30");
  }

  private static void reject(Builder builder) {
    assertThatThrownBy(() -> BillingCommandMapper.toCommand(SAGA.toString(), builder.build()))
        .isInstanceOf(BillingCommandRejectedException.class);
  }

  private static BillingCheckoutMessage command(String total, String currency) {
    return builder().payload(payload(new BigDecimal(total), currency)).build();
  }

  private static BillingCheckoutMessage.Payload payload(BigDecimal total, String currency) {
    return new BillingCheckoutMessage.Payload(total, currency);
  }

  private static Builder builder() {
    return new Builder();
  }

  private static final class Builder {
    private UUID eventId = EVENT;
    private String type = "IssueInvoice";
    private Integer version = 1;
    private String occurredAt = AT;
    private UUID sagaId = SAGA;
    private UUID orderId = ORDER;
    private BillingCheckoutMessage.Payload payload =
        new BillingCheckoutMessage.Payload(new BigDecimal("25.30"), "COP");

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

    Builder payload(BillingCheckoutMessage.Payload value) {
      this.payload = value;
      return this;
    }

    BillingCheckoutMessage build() {
      return new BillingCheckoutMessage(
          eventId, type, version, occurredAt, sagaId, orderId, payload);
    }
  }
}
