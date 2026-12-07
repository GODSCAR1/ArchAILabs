package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

class OrderProjectionRecoveryIT extends OrderProjectionTestSupport {
  private static final String SUMMARY_PROJECTOR = "orderSummaryProjectionListener";
  private static final String DETAIL_PROJECTOR = "orderDetailProjectionListener";

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;

  @Test
  @DisplayName("Cinco comandos durante una parada se recuperan")
  void should_recover_all_commands_when_projection_is_reenabled() throws Exception {
    jdbc.update("insert into stock(product_id,available) values (?, 20)", product);
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .atPriority(1)
                .willReturn(
                    okJson("[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]")));
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    stopListener(SUMMARY_PROJECTOR);
    stopListener(DETAIL_PROJECTOR);
    try {
      for (int i = 0; i < 5; i++) {
        mvc.perform(
                post("/api/orders")
                    .header("Authorization", "Bearer " + bearer)
                    .contentType("application/json")
                    .content(
                        JSON.writeValueAsString(
                            Map.of(
                                "lines",
                                java.util.List.of(Map.of("productId", product, "quantity", 1))))))
            .andExpect(status().isAccepted());
      }
      publishPendingEvents();
      assertThat(mongo.getCollection("order_summaries").countDocuments()).isZero();
      assertThat(mongo.getCollection("order_details").countDocuments()).isZero();
    } finally {
      startListener(SUMMARY_PROJECTOR);
      startListener(DETAIL_PROJECTOR);
    }
    var orders = jdbc.queryForList("select * from orders order by id");
    awaitOrderProjections();
    assertThat(mongo.getCollection("order_summaries").countDocuments()).isEqualTo(5);
    assertThat(mongo.getCollection("order_details").countDocuments()).isEqualTo(5);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(20);
  }
}
