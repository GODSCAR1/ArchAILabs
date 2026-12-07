package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonContent;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** Entrada HTTP real con participantes, outboxes y relays de la base común. */
abstract class CheckoutHttpSupport extends CheckoutSupport {
  static final JsonMapper JSON = JsonMapper.builder().build();
  final UUID customer = UUID.randomUUID();
  final UUID product = UUID.randomUUID();
  @Autowired MockMvc mvc;
  @Autowired AccessTokenIssuer issuer;
  String bearer;

  @BeforeEach
  void prepare_http_checkout() {
    bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    stock(product, 10);
    price(100);
  }

  void price(long amount) {
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    okJson(
                        """
                        [{"id":"%s","sku":"SKU","amount":%d}]
                        """
                            .formatted(product, amount))));
  }

  String body(int quantity) {
    return """
    {"lines":[{"productId":"%s","quantity":%d}]}
    """
        .formatted(product, quantity);
  }

  ResultActions place(int quantity) throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", "Bearer " + bearer)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(quantity)));
  }

  UUID accepted(int quantity) throws Exception {
    var response = place(quantity).andExpect(status().isAccepted()).andReturn().getResponse();
    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);
    assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
    assertThat(new JsonContent(response.getContentAsString()))
        .isStrictlyEqualTo(
            """
            {"id":"%s","status":"PENDING","lines":[{"productId":"%s","quantity":%d}]}
            """
                .formatted(id, product, quantity));
    assertThat(available(product)).isEqualTo(10);
    return id;
  }

  void assertNoAuthorizations() {
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  PurchaseSnapshot purchaseSnapshot() {
    return new PurchaseSnapshot(
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from order_lines order by order_id, product_id"),
        jdbc.queryForList("select * from outbox_event order by id"),
        new CheckoutRows(
            jdbc.queryForList("select * from checkout_saga order by id"),
            jdbc.queryForList("select * from checkout_command_outbox order by id")),
        jdbc.queryForList("select * from stock order by product_id"));
  }

  record CheckoutRows(List<Map<String, Object>> sagas, List<Map<String, Object>> commands) {}

  record PurchaseSnapshot(
      List<Map<String, Object>> orders,
      List<Map<String, Object>> lines,
      List<Map<String, Object>> events,
      CheckoutRows checkout,
      List<Map<String, Object>> stock) {
    void assertSame(PurchaseSnapshot actual) {
      assertThat(actual).isEqualTo(this);
    }
  }
}
