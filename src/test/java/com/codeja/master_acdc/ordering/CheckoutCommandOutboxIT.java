package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class CheckoutCommandOutboxIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));

  @Test
  @DisplayName("Comandos llegan al participante correcto")
  void should_publish_to_participant_when_command_is_remote() {
    UUID saga = newSaga();
    UUID order = orderId(saga);
    spiedCheckoutCommands.enqueue(
        List.of(
            new CheckoutCommand.ReserveStock(saga, order, List.of(new OrderLine(PRODUCT, 2))),
            new CheckoutCommand.ReleaseStock(saga, order),
            new CheckoutCommand.CapturePayment(saga, order, new BigDecimal("25.30"), EUR),
            new CheckoutCommand.RefundPayment(saga, order)));
    while (pendingCommands() > 0) {
      checkoutRelay.publishPending();
    }

    List<String> inventory = kafkaClient().commands(CheckoutKafka.INVENTORY_COMMANDS, saga, 2);
    List<String> payments = kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, saga, 2);
    assertThat(inventory).hasSize(2);
    assertThat(payments).hasSize(2);
    assertThat(inventory).anySatisfy(json -> assertValid("reserve-stock", json));
    assertThat(inventory).anySatisfy(json -> assertValid("release-stock", json));
    assertThat(payments).anySatisfy(json -> assertValid("capture-payment", json));
    assertThat(payments).anySatisfy(json -> assertValid("refund-payment", json));
  }

  @Test
  void should_keep_exact_amount_when_capture_uses_boundary_values() {
    UUID saga = newSaga();
    UUID order = orderId(saga);
    for (String total : List.of("0", "25.3000", "99999999999999999.99")) {
      spiedCheckoutCommands.enqueue(
          List.of(new CheckoutCommand.CapturePayment(saga, order, new BigDecimal(total), EUR)));
    }
    while (pendingCommands() > 0) {
      checkoutRelay.publishPending();
    }

    List<String> sent = kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, saga, 3);
    assertThat(sent)
        .allSatisfy(
            json -> {
              assertValid("capture-payment", json);
              assertThat(JSON.readTree(json).path("payload").path("currency").asText())
                  .isEqualTo("EUR");
            });
  }

  @Test
  void should_reject_capture_when_amount_is_outside_contract() {
    UUID saga = newSaga();
    UUID order = orderId(saga);

    assertThatThrownBy(
            () ->
                spiedCheckoutCommands.enqueue(
                    List.of(
                        new CheckoutCommand.CapturePayment(
                            saga, order, new BigDecimal("25.301"), EUR))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from checkout_command_outbox where saga_id = ?",
                Integer.class,
                saga))
        .isZero();
  }

  private UUID newSaga() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    jdbc.update("delete from checkout_command_outbox where saga_id = ?", saga);
    return saga;
  }

  private UUID orderId(UUID saga) {
    return jdbc.queryForObject("select order_id from checkout_saga where id = ?", UUID.class, saga);
  }

  private void assertValid(String file, String json) {
    assertThat(
            SCHEMAS
                .getSchema(
                    JSON.readTree(Path.of("api", "events", file + ".v1.schema.json").toFile()))
                .validate(JSON.readTree(json)))
        .isEmpty();
  }
}
