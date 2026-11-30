package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@ExtendWith(OutputCaptureExtension.class)
class PaymentFailureCheckoutIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  private final UUID product = UUID.randomUUID();
  private UUID order;
  private String bearer;

  @BeforeEach
  void prepare() {
    UUID customer = UUID.randomUUID();
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]")));
    newOrder(customer);
  }

  @Test
  @DisplayName("Rechazos de pagos conservan diagnóstico sin exponerlo")
  void should_keep_diagnostics_private_when_payments_declines(CapturedOutput output)
      throws Exception {
    for (int code : new int[] {402, 409}) {
      String type = code == 402 ? "payment-declined" : "idempotency-conflict";
      wiremock()
          .register(
              com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                  .atPriority(1)
                  .willReturn(
                      aResponse()
                          .withStatus(code)
                          .withHeader("Content-Type", "application/problem+json")
                          .withBody(
                              "{\"type\":\"https://api.master-acdc.dev/problems/"
                                  + type
                                  + "\",\"detail\":\"private-payment-marker\"}")));
      confirm()
          .andExpect(status().isPaymentRequired())
          .andExpect(
              jsonPath("$.type").value("https://api.master-acdc.dev/problems/payment-declined"));
      assertState(1);
      assertThat(output)
          .contains("HTTP " + code, "https://api.master-acdc.dev/problems/" + type)
          .doesNotContain("private-payment-marker", bearer);
      newOrder(
          jdbc.queryForObject("select customer_id from orders where id = ?", UUID.class, order));
    }
  }

  @Test
  @DisplayName("Conexión reiniciada de pagos permite reintentar")
  void should_keep_attempt_when_payment_connection_resets() throws Exception {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    confirm()
        .andExpect(status().isBadGateway())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/payment-unavailable"));
    assertState(0);
    wiremock()
        .verifyThat(
            1,
            postRequestedFor(urlEqualTo("/authorizations"))
                .withHeader("Idempotency-Key", equalTo("order-" + order + "-0")));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from order_confirmation_outbox where order_id = ?",
                Integer.class,
                order))
        .isZero();
  }

  private void newOrder(UUID customer) {
    order = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
  }

  private org.springframework.test.web.servlet.ResultActions confirm() throws Exception {
    return mvc.perform(
        post("/api/orders/{id}/confirmation", order).header("Authorization", "Bearer " + bearer));
  }

  private void assertState(int attempt) {
    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select payment_attempt from orders where id = ?", Integer.class, order))
        .isEqualTo(attempt);
    assertThat(
            jdbc.queryForObject(
                "select payment_amount from orders where id = ?", BigDecimal.class, order))
        .isEqualByComparingTo("200");
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
  }
}
