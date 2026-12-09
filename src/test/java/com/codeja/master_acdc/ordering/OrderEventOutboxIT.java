package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderEventOutboxIT extends OrderEventSupport {

  @Test
  @DisplayName("Creación captura nombres y momento del pedido")
  void should_capture_names_when_order_is_created() throws Exception {
    UUID id = create();
    assertHistory(id, "placed");
    var payload = JSON.readTree(history(id).getFirst().payload());
    assertThat(payload.path("customerId").asText()).isEqualTo(customer.toString());
    assertThat(payload.path("customerName").asText()).isEqualTo("Order fixture");
    assertThat(payload.path("lines").get(0).path("productName").asText()).isEqualTo("Producto");
    assertThat(payload.path("lines").get(0).path("productId").asText())
        .isEqualTo(product.toString());
    assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
    assertThat(Instant.parse(payload.path("placedAt").asText()))
        .isEqualTo(Instant.parse(payload.path("occurredAt").asText()));
    var original = history(id);
    jdbc.update("update customers set name = 'Otro' where id = ?", customer);
    assertThat(history(id)).isEqualTo(original);
    assertThat(stock()).isEqualTo(10);
    wiremock().verifyThat(1, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 500})
  @DisplayName("Nombres ausentes no impiden crear")
  void should_allow_missing_names_when_customer_or_catalog_names_are_absent(int response)
      throws Exception {
    UUID account =
        jdbc.queryForObject(
            "select id from user_account where customer_id = ?", UUID.class, customer);
    org.mockito.Mockito.doReturn(
            java.util.Optional.of(
                new com.codeja.master_acdc.ordering.api.CurrentOrderActor.Actor(
                    account, UUID.randomUUID())))
        .when(spiedOrderActor)
        .current();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .atPriority(1)
                .willReturn(
                    aResponse()
                        .withStatus(response)
                        .withHeader("Content-Type", "application/json")
                        .withBody("[]")));
    UUID id = create();
    var payload = JSON.readTree(history(id).getFirst().payload());
    assertThat(payload.path("customerName").isNull()).isTrue();
    assertThat(payload.path("lines").get(0).path("productName").isNull()).isTrue();
    assertThat(stock()).isEqualTo(10);
    assertHistory(id, "placed");
  }

  @Test
  @DisplayName("Crear confirmar y reembolsar produce versiones consecutivas")
  void should_record_consecutive_versions_when_order_is_paid_and_refunded() throws Exception {
    UUID id = paid(create());
    command(id, "refund")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REFUNDED"));
    assertHistory(id, "placed", "confirmed", "refunded");
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  @DisplayName("Pago rechazado registra rechazo sin transiciones PAYING")
  void should_record_rejection_without_paying_transition_when_payment_is_declined()
      throws Exception {
    UUID id = create();
    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    sendReply(CheckoutKafka.paymentDeclined(id), id);
    settleCheckout();

    assertThat(orderStatus(id)).isEqualTo("REJECTED");
    assertHistory(id, "placed", "rejected");
    assertThat(stock()).isEqualTo(10);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isEqualTo(1);
  }

  @Test
  @DisplayName("Cancelar un pedido pendiente registra su transición")
  void should_record_cancellation_when_legacy_pending_order_is_cancelled() throws Exception {
    UUID id = legacyPending();
    command(id, "cancellation").andExpect(status().isOk());
    assertThat(history(id))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.type()).isEqualTo("order.cancelled.v1");
              assertThat(row.version()).isEqualTo(2);
            });
    assertThat(stock()).isEqualTo(10);
  }

  @Test
  @DisplayName("Cancelación rechazada de PAID conserva el historial")
  void should_preserve_paid_history_when_cancellation_is_rejected() throws Exception {
    UUID id = paid(create());
    var previous = history(id);
    command(id, "cancellation")
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-cancellable"));
    assertThat(history(id)).isEqualTo(previous);
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  @DisplayName("Rechazo por estado no añade eventos")
  void should_preserve_history_when_order_is_already_cancelled() throws Exception {
    UUID id = legacyPending();
    command(id, "cancellation").andExpect(status().isOk());
    var previous = history(id);
    command(id, "cancellation")
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-cancellable"));
    assertThat(history(id)).isEqualTo(previous);
    assertThat(stock()).isEqualTo(10);
  }

  @Test
  @DisplayName("Confirmación por SAGA y cancelación legada mantienen sus efectos separados")
  void should_keep_checkout_effects_separated_when_legacy_order_is_cancelled() throws Exception {
    UUID paid = paid(create());
    UUID legacy = legacyPending();
    command(legacy, "cancellation").andExpect(status().isOk());

    assertThat(orderStatus(paid)).isEqualTo("PAID");
    assertHistory(paid, "placed", "confirmed");
    assertThat(history(paid)).noneMatch(row -> "order.cancelled.v1".equals(row.type()));
    assertThat(orderStatus(legacy)).isEqualTo("CANCELLED");
    assertThat(stock()).isEqualTo(10);
  }

  private UUID legacyPending() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", id, product);
    jdbc.update("update stock set available = 8 where product_id = ?", product);
    return id;
  }
}
