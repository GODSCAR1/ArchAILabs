package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

abstract class OrderEventSupport extends CheckoutSupport {
  static final JsonMapper JSON = JsonMapper.builder().build();
  final UUID customer = UUID.randomUUID();
  final UUID product = UUID.randomUUID();
  @Autowired MockMvc mvc;
  @Autowired AccessTokenIssuer issuer;
  String owner;
  String support;

  @BeforeEach
  void prepare_events() {
    owner = "Bearer " + OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    support = "Bearer " + OrderBearer.issue(jdbc, issuer, null, "SUPPORT");
    jdbc.update(
        """
        insert into stock (product_id, available) values (?, 10)
        """,
        product);
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .willReturn(
                    okJson(
                        "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"name\":\"Producto\"}]")));
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .willReturn(
                    okJson("[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]")));
    authorized();
  }

  ResultActions createRequest() throws Exception {
    return mvc.perform(
        post("/api/orders")
            .header("Authorization", owner)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"));
  }

  UUID create() throws Exception {
    return id(createRequest().andExpect(status().isAccepted()).andReturn());
  }

  /** Reserva y confirma por mensajes; deja el pedido en PAID. */
  UUID paid(UUID id) {
    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    sendReply(CheckoutKafka.paymentCaptured(id), id);
    settleCheckout();
    assertThat(orderStatus(id)).isEqualTo("PAID");
    return id;
  }

  UUID id(MvcResult result) throws Exception {
    return UUID.fromString(
        JSON.readTree(result.getResponse().getContentAsString()).path("id").asText());
  }

  ResultActions command(UUID id, String action) throws Exception {
    return mvc.perform(
        post("/api/orders/{id}/" + action, id)
            .header("Authorization", "refund".equals(action) ? support : owner));
  }

  void authorized() {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .atPriority(1)
                .willReturn(okJson("{\"status\":\"AUTHORIZED\"}")));
  }

  void paymentFailure(int mode) {
    var response =
        switch (mode) {
          case 402 -> okJson("{\"status\":\"DECLINED\"}");
          case 504 -> aResponse().withStatus(200).withFixedDelay(3000);
          case 500 -> aResponse().withStatus(500);
          case 0 ->
              aResponse()
                  .withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER);
          default -> throw new IllegalArgumentException("Unknown test failure");
        };
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .atPriority(1)
                .willReturn(response));
  }

  List<EventRow> history(UUID id) {
    return jdbc.query(
        """
        select aggregate_version, event_type, payload::text from outbox_event
        where aggregate_id = ? and event_type not like 'order.checkout-progressed.%'
        order by aggregate_version, id
        """,
        (rs, index) -> new EventRow(rs.getInt(1), rs.getString(2), rs.getString(3)), id);
  }

  void assertHistory(UUID id, String... types) {
    var rows = history(id);
    assertThat(rows)
        .extracting(EventRow::type)
        .containsExactly(
            java.util.Arrays.stream(types)
                .map(type -> "order." + type + ".v1")
                .toArray(String[]::new));
    assertThat(rows)
        .extracting(EventRow::version)
        .containsExactlyElementsOf(
            java.util.stream.IntStream.rangeClosed(1, types.length).boxed().toList());
    assertThat(
            jdbc.queryForObject(
                """
                select version from orders where id = ?
                """,
                Integer.class,
                id))
        .isEqualTo(types.length);
  }

  int stock() {
    return jdbc.queryForObject(
        """
        select available from stock where product_id = ?
        """,
        Integer.class,
        product);
  }

  record EventRow(int version, String type, String payload) {}
}
