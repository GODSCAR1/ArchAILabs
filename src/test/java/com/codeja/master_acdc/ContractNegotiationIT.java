package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.identity.IdentityIntegrationSupport;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

class ContractNegotiationIT extends IdentityIntegrationSupport {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private Path exportDirectory;

  @Test
  @DisplayName("Descarga conserva representación binaria")
  void should_preserve_bytes_when_export_is_requested_as_binary() throws Exception {
    byte[] bytes = {1, 2, 3};
    Files.write(exportDirectory.resolve("contract.csv"), bytes);
    mvc.perform(
            get("/api/admin/exports")
                .param("name", "contract.csv")
                .header("Authorization", "Bearer " + OrderBearer.issue(jdbc, issuer, null, "ADMIN"))
                .accept(MediaType.APPLICATION_OCTET_STREAM))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
        .andExpect(content().bytes(bytes));
  }

  @Test
  @DisplayName("Negociación incompatible no ejecuta la operación")
  void should_preserve_order_and_stock_when_accept_is_incompatible() throws Exception {
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String token = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    jdbc.update("insert into stock (product_id, available) values (?, 7)", product);
    var orders = jdbc.queryForList("select * from orders order by id");
    var stock = jdbc.queryForList("select * from stock order by product_id");
    mvc.perform(
            post("/api/orders")
                .header("Authorization", "Bearer " + token)
                .accept(MediaType.TEXT_PLAIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":1}]}"))
        .andExpect(status().isNotAcceptable());
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
    assertThat(jdbc.queryForList("select * from stock order by product_id")).isEqualTo(stock);
  }
}
