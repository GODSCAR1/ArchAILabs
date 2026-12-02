package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionBatch;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.web.servlet.MockMvc;

class OrderProjectionRecoveryIT extends OrderProjectionTestSupport {
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;

  @Autowired
  @Qualifier("summaryProjectionBatch") private OrderProjectionBatch summaryBatch;

  @Autowired
  @Qualifier("detailProjectionBatch") private OrderProjectionBatch detailBatch;

  @Test
  @DisplayName("Cinco comandos durante una parada se recuperan")
  void should_recover_all_commands_when_projection_is_reenabled() throws Exception {
    jdbc.update("insert into stock(product_id,available) values (?, 20)", product);
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    projectionControl.setEnabled(false);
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
          .andExpect(status().isCreated());
    }
    summaryBatch.run();
    detailBatch.run();
    assertThat(mongo.getCollection("order_summaries").countDocuments()).isZero();
    assertThat(checkpoint("order-summaries")).isZero();
    var orders = jdbc.queryForList("select * from orders order by id");
    awaitOrderProjections();
    assertThat(mongo.getCollection("order_summaries").countDocuments()).isEqualTo(5);
    assertThat(mongo.getCollection("order_details").countDocuments()).isEqualTo(5);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(15);
    assertThat(checkpoint("order-summaries")).isEqualTo(5);
    assertThat(checkpoint("order-details")).isEqualTo(5);
  }
}
