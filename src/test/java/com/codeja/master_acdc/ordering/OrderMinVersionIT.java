package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

class OrderMinVersionIT extends OrderProjectionTestSupport {
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  private String bearer;

  @BeforeEach
  void prepare_order() {
    seedPlaced();
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
  }

  @Test
  @DisplayName("Versión mínima alcanzada devuelve la vista")
  void should_return_detail_when_minimum_version_is_reached() throws Exception {
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    transition("order.confirmed.v1", 3, "PAYING", "PAID");
    awaitOrderProjections();
    request(id, "3")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"))
        .andExpect(jsonPath("$.version").doesNotExist())
        .andExpect(jsonPath("$.history").doesNotExist());
    unchanged();
  }

  @Test
  @DisplayName("Vista ausente o retrasada solicita reintento")
  void should_request_retry_when_view_is_absent_incomplete_or_stale() throws Exception {
    assertPending(request(id, "3"));
    mongo.insert(
        new Document("_id", id)
            .append("snapshotComplete", false)
            .append("version", 0)
            .append("customerId", customer),
        "order_details");
    assertPending(request(id, "3"));
    transition("order.payment-started.v1", 2, "PENDING", "PAYING");
    awaitOrderProjections();
    assertPending(request(id, "3"));
    unchanged();
  }

  @Test
  @DisplayName("Pagar y consultar inmediatamente no devuelve el estado anterior")
  void should_not_return_old_state_when_query_follows_payment_etag() throws Exception {
    awaitOrderProjections();
    jdbc.update("update orders set payment_amount = 10 where id = ?", id);
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(
                    com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo("/authorizations"))
                .willReturn(
                    com.github.tomakehurst.wiremock.client.WireMock.okJson(
                        "{\"status\":\"AUTHORIZED\"}")));
    mvc.perform(
            post("/api/orders/{id}/confirmation", id).header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andExpect(header().string("ETag", "\"3\""));
    var before = jdbc.queryForList("select * from orders");
    assertPending(request(id, "3"));
    awaitOrderProjections();
    request(id, "3").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
    assertThat(jdbc.queryForList("select * from orders")).isEqualTo(before);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "x", "1.5", "2147483648"})
  @DisplayName("Versión mínima inválida se rechaza")
  void should_reject_minimum_when_value_is_invalid(String minimum) throws Exception {
    request(id, minimum)
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/invalid-order-min-version"));
    unchanged();
  }

  @Test
  @DisplayName("Versión mínima no amplía la propiedad")
  void should_hide_foreign_view_when_minimum_is_higher_than_its_version() throws Exception {
    awaitOrderProjections();
    bearer = OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "CUSTOMER");
    request(id, "99")
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    unchanged();
  }

  @Test
  @DisplayName("Sin cliente asociado no se espera una proyección")
  void should_hide_detail_when_customer_has_no_association() throws Exception {
    bearer = OrderBearer.issue(jdbc, issuer, null, "CUSTOMER");
    request(id, "3")
        .andExpect(status().isNotFound())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/order-not-found"));
    unchanged();
  }

  private ResultActions request(UUID target, String minimum) throws Exception {
    return mvc.perform(
        get("/api/orders/{id}", target)
            .param("minVersion", minimum)
            .header("Authorization", "Bearer " + bearer));
  }

  private void assertPending(ResultActions result) throws Exception {
    result
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/order-projection-pending"))
        .andExpect(jsonPath("$.lines").doesNotExist());
  }

  private void unchanged() {
    assertThat(jdbc.queryForMap("select status, version from orders where id = ?", id))
        .containsEntry("status", "PENDING")
        .containsEntry("version", 1);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }
}
