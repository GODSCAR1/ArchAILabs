package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

class ContractNegotiationIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Negociación incompatible no ejecuta la operación")
  void should_reject_before_authorizing_when_accept_is_incompatible() throws Exception {
    mvc.perform(
            post("/api/payments/authorizations")
                .header(
                    "Authorization",
                    "Bearer " + TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER"))
                .header("Idempotency-Key", "negotiation")
                .accept(MediaType.TEXT_PLAIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isNotAcceptable());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payments.authorizations", Long.class))
        .isZero();
  }
}
