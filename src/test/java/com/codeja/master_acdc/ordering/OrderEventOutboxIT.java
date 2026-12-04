package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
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
    jdbc.update(
        """
        update customers set name = 'Otro' where id = ?
        """,
        customer);
    assertThat(history(id)).isEqualTo(original);
    assertThat(stock()).isEqualTo(8);
    wiremock().verifyThat(1, getRequestedFor(urlPathEqualTo("/internal/catalog/products")));
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 500})
  @DisplayName("Nombres ausentes no impiden crear")
  void should_allow_missing_names_when_customer_or_catalog_names_are_absent(int response)
      throws Exception {
    // La FK de Identidad impide un huérfano real; el puerto permite probar su lectura degradada.
    UUID account =
        jdbc.queryForObject(
            """
            select id from user_account where customer_id = ?
            """,
            UUID.class,
            customer);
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
    assertThat(stock()).isEqualTo(8);
    assertHistory(id, "placed");
  }

  @Test
  @DisplayName("Pago autorizado confirma pedido y proyecta stock")
  void should_confirm_and_keep_stock_when_payment_is_authorized() throws Exception {
    UUID id = create();

    command(id, "confirmation")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("PAID"))
        .andExpect(jsonPath("$.customerId").doesNotExist());

    assertHistory(id, "placed", "payment-started", "confirmed");
    assertThat(stock()).isEqualTo(8);
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from outbox_event
                where aggregate_id = ? and event_type = 'order.confirmed.v1'
                """,
                Integer.class,
                id))
        .isEqualTo(1);
    // El saldo se proyecta desde la reserva de la creación, no desde la confirmación.
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from inventory_stock_outbox where product_id = ?
                """,
                Integer.class,
                product))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("Cancelar un pedido pendiente registra su transición")
  void should_record_cancellation_when_pending_order_is_cancelled() throws Exception {
    UUID id = create();
    command(id, "cancellation").andExpect(status().isOk());
    assertHistory(id, "placed", "cancelled");
    assertThat(stock()).isEqualTo(10);
  }

  @Test
  @DisplayName("Cancelar un pedido pagado conserva su historial")
  void should_preserve_paid_history_when_order_is_cancelled() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    command(id, "cancellation").andExpect(status().isOk());
    assertHistory(id, "placed", "payment-started", "confirmed", "cancelled");
    assertThat(stock()).isEqualTo(10);
  }

  @Test
  @DisplayName("Confirmación y cancelación conservan sus efectos anteriores")
  void should_keep_old_outbox_and_release_once_when_paid_order_is_cancelled() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    command(id, "cancellation").andExpect(status().isOk());
    command(id, "cancellation").andExpect(status().isConflict());
    assertThat(stock()).isEqualTo(10);
    assertHistory(id, "placed", "payment-started", "confirmed", "cancelled");
    var payload = JSON.readTree(history(id).get(2).payload());
    assertThat(payload.path("productIds").get(0).asText()).isEqualTo(product.toString());
    assertThat(
            JSON.readTree(history(id).get(3).payload())
                .path("lines")
                .get(0)
                .path("quantity")
                .asInt())
        .isEqualTo(2);
  }

  @Test
  @DisplayName("Rechazo por estado no añade eventos")
  void should_preserve_history_when_order_is_already_cancelled() throws Exception {
    UUID id = create();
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
  @DisplayName("Crear confirmar y reembolsar produce versiones consecutivas")
  void should_record_consecutive_versions_when_order_is_paid_and_refunded() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    command(id, "refund")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REFUNDED"));
    assertHistory(id, "placed", "payment-started", "confirmed", "refunded");
    assertThat(stock()).isEqualTo(8);
  }

  @ParameterizedTest
  @ValueSource(ints = {402, 504, 500, 0})
  @DisplayName("Pago rechazado o timeout conserva entrada y salida de PAYING")
  void should_preserve_failed_attempt_when_gateway_declines_times_out_or_fails(int failure)
      throws Exception {
    UUID id = create();
    paymentFailure(failure);
    int expected = failure == 402 ? 402 : failure == 504 ? 504 : 502;
    command(id, "confirmation")
        .andExpect(status().is(expected))
        .andExpect(
            jsonPath("$.type")
                .value(
                    "https://api.master-acdc.dev/problems/"
                        + (failure == 402
                            ? "payment-declined"
                            : failure == 504 ? "payment-timeout" : "payment-unavailable")));
    assertHistory(id, "placed", "payment-started", "payment-abandoned");
    assertThat(
            jdbc.queryForObject(
                """
                select status from orders where id = ?
                """,
                String.class,
                id))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                """
                select payment_amount from orders where id = ?
                """,
                BigDecimal.class,
                id))
        .isEqualByComparingTo("200");
    assertThat(
            jdbc.queryForObject(
                """
                select payment_attempt from orders where id = ?
                """,
                Integer.class,
                id))
        .isEqualTo(failure == 402 ? 1 : 0);
    assertThat(stock()).isEqualTo(8);
  }

  @ParameterizedTest
  @ValueSource(ints = {402, 504, 500, 0})
  @DisplayName("Reintentar el pago continúa la secuencia")
  void should_continue_history_and_attempt_key_when_failed_payment_is_retried(int failure)
      throws Exception {
    UUID id = create();
    paymentFailure(failure);
    command(id, "confirmation")
        .andExpect(status().is(failure == 402 ? 402 : failure == 504 ? 504 : 502));
    authorized();
    wiremock().resetRequests();
    command(id, "confirmation").andExpect(status().isOk());
    assertHistory(
        id, "placed", "payment-started", "payment-abandoned", "payment-started", "confirmed");
    wiremock()
        .verifyThat(
            1,
            postRequestedFor(urlEqualTo("/authorizations"))
                .withHeader(
                    "Idempotency-Key", equalTo("order-" + id + "-" + (failure == 402 ? 1 : 0)))
                .withRequestBody(
                    com.github.tomakehurst.wiremock.client.WireMock.equalToJson(
                        "{\"amount\":200,\"currency\":\"COP\"}")));
    wiremock().verifyThat(0, getRequestedFor(urlPathEqualTo("/internal/catalog/prices")));
    assertThat(stock()).isEqualTo(8);
  }

  @Test
  void should_not_add_events_when_price_lookup_fails_before_start() throws Exception {
    UUID id = create();
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(503)));
    command(id, "confirmation").andExpect(status().isServiceUnavailable());
    assertHistory(id, "placed");
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  @Test
  void should_not_leave_order_or_event_when_stock_is_insufficient() throws Exception {
    jdbc.update(
        """
        update stock set available = 1 where product_id = ?
        """,
        product);
    createRequest().andExpect(status().isConflict());
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from orders where customer_id = ?
                """,
                Integer.class,
                customer))
        .isZero();
    assertThat(stock()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from outbox_event where payload->>'customerId' = ?
                """,
                Integer.class,
                customer.toString()))
        .isZero();
  }

  @Test
  void should_record_refund_when_existing_order_was_shipped() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());
    jdbc.update(
        """
        update orders set status = 'SHIPPED' where id = ?
        """,
        id);
    command(id, "refund").andExpect(status().isOk());
    assertHistory(id, "placed", "payment-started", "confirmed", "refunded");
    assertThat(JSON.readTree(history(id).getLast().payload()).path("fromStatus").asText())
        .isEqualTo("SHIPPED");
    assertThat(stock()).isEqualTo(8);
  }
}
