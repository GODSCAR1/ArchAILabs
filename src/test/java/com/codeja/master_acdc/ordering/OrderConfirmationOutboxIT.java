package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

class OrderConfirmationOutboxIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private RSAKey key;

  @Test
  @DisplayName("Pago autorizado confirma pedido y proyecta stock")
  void should_project_stock_when_authorized_payment_is_confirmed() throws Exception {
    UUID customer = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    seed(order, customer, product);
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(204)));
    wiremock()
        .register(
            post(urlEqualTo("/authorizations"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));

    mvc.perform(
            post("/api/orders/{id}/confirmation", order)
                .header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"))
        .andExpect(jsonPath("$.customerId").doesNotExist());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from order_confirmation_outbox where order_id = ?",
                Integer.class,
                order))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(7);
    assertPublished(product);
    assertProcessed(order);
  }

  private void assertProcessed(UUID order) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(
                        jdbc.queryForObject(
                            """
                            select processed_at is not null from order_confirmation_outbox where order_id = ?
                            """,
                            Boolean.class,
                            order))
                    .isTrue());
  }

  private void assertPublished(UUID product) throws Exception {
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                wiremock()
                    .verifyThat(
                        putRequestedFor(urlEqualTo("/internal/catalog/stock"))
                            .withHeader("Authorization", matching("Bearer .+"))
                            .withRequestBody(
                                equalToJson(
                                    "[{\"productId\":\"" + product + "\",\"available\":7}]"))));
    var requests =
        wiremock()
            .find(
                putRequestedFor(urlEqualTo("/internal/catalog/stock"))
                    .withRequestBody(
                        equalToJson("[{\"productId\":\"" + product + "\",\"available\":7}]")));
    String authorization = requests.getFirst().getHeader("Authorization");
    assertThat(authorization).startsWith("Bearer ");
    var jwt =
        NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey())
            .build()
            .decode(authorization.substring(7));
    assertThat(jwt.getAudience()).containsExactly("catalog-service");
    assertThat(jwt.getClaimAsStringList("roles")).containsExactly("SERVICE");
  }

  @Test
  @DisplayName("Fallo al registrar confirmación revierte ambos cambios")
  void should_leave_order_paying_when_outbox_fails_after_authorization() {
    UUID customer = UUID.randomUUID();
    UUID order = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    seed(order, customer, product);
    wiremock()
        .register(
            post(urlEqualTo("/authorizations"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));
    failConfirmationEvent();

    assertThatThrownBy(
            () ->
                mvc.perform(
                    post("/api/orders/{id}/confirmation", order)
                        .header("Authorization", "Bearer " + bearer)))
        .hasRootCauseInstanceOf(DataIntegrityViolationException.class);
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order))
        .isEqualTo("PAYING");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from order_confirmation_outbox where order_id = ?",
                Integer.class,
                order))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(7);
  }

  private void failConfirmationEvent() {
    doThrow(new DataIntegrityViolationException("test failure"))
        .when(spiedOrderEvents)
        .publish(
            org.mockito.ArgumentMatchers.argThat(
                events ->
                    events.stream()
                        .anyMatch(
                            com.codeja.master_acdc.ordering.domain.event.OrderConfirmed.class
                                ::isInstance)));
  }

  private void seed(UUID order, UUID customer, UUID product) {
    jdbc.update(
        """
        insert into orders (id, customer_id, status, payment_amount) values (?, ?, 'PENDING', 100)
        """,
        order,
        customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 1)",
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 7)", product);
  }
}
