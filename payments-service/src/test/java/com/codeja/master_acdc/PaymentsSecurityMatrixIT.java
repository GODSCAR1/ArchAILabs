package com.codeja.master_acdc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.client.WireMock;
import java.util.UUID;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

class PaymentsSecurityMatrixIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Matriz de autorización de pagos")
  void should_apply_permission_matrix_when_authorizing() throws Exception {
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Idempotency-Key", "anonymous")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")))
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
    for (String role : new String[] {"CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "ADMIN"}) {
      var response =
          mvc.perform(
              post("/api/payments/authorizations")
                  .header(
                      "Authorization",
                      "Bearer " + TestTokens.issue(UUID.randomUUID().toString(), role))
                  .header("Idempotency-Key", role)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":1,\"currency\":\"COP\"}"));
      if ("CUSTOMER".equals(role)) {
        response.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORIZED"));
      } else {
        response
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
      }
    }
    Assertions.assertThat(
            jdbc.queryForObject(
                """
                SELECT count(*) FROM payments.authorizations
                """,
                Long.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("Token inválido o claves no disponibles")
  void should_reject_when_token_is_invalid() throws Exception {
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Authorization", "Bearer invalid")
                .header("Idempotency-Key", "invalid")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
    String wrongAudience = TestTokens.issueForAudience("user", "wrong-audience", "CUSTOMER");
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Authorization", "Bearer " + wrongAudience)
                .header("Idempotency-Key", "wrong-audience")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  @Test
  @DisplayName("Un token sin roles no autoriza pagos")
  void should_forbid_when_token_has_no_roles() throws Exception {
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Authorization", "Bearer " + TestTokens.issue("user"))
                .header("Idempotency-Key", "no-role")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
  }

  @Test
  @DisplayName("Sin claves JWKS disponibles no se autoriza el pago")
  void should_reject_when_jwks_is_unavailable_and_key_is_not_cached() throws Exception {
    wiremock()
        .register(
            WireMock.get(WireMock.urlEqualTo("/.well-known/jwks.json"))
                .atPriority(1)
                .willReturn(WireMock.serverError()));
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Authorization", "Bearer " + TestTokens.issueWithUnknownKey("user"))
                .header("Idempotency-Key", "no-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  @Test
  @DisplayName("Health público")
  void should_expose_health_when_called_anonymously() throws Exception {
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    for (String role : new String[] {"CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "ADMIN"}) {
      mvc.perform(
              get("/actuator/health")
                  .header("Authorization", "Bearer " + TestTokens.issue("user", role)))
          .andExpect(status().isOk());
    }
  }
}
