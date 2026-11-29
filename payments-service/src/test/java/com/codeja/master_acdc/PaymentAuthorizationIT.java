package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

class PaymentAuthorizationIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Importe autorizado")
  void should_authorize_when_amount_is_within_the_limit() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    authorize(token, "limit", "5000000")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("AUTHORIZED"));
    assertThat(count()).isEqualTo(1);
  }

  @Test
  @DisplayName("Importe superior al máximo")
  void should_decline_when_amount_exceeds_the_limit() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    authorize(token, "limit", "5000001")
        .andExpect(status().isPaymentRequired())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/payment-declined"))
        .andExpect(jsonPath("$.detail").isNotEmpty());
    assertThat(count()).isEqualTo(1);
  }

  @Test
  @DisplayName("Repetición idéntica")
  void should_repeat_result_when_subject_and_body_are_the_same() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    authorize(token, "one", "1").andExpect(status().isOk());
    authorize(token, "one", "1").andExpect(status().isOk());
    assertThat(count()).isEqualTo(1);
    authorize(token, "rejected", "5000001").andExpect(status().isPaymentRequired());
    authorize(token, "rejected", "5000001").andExpect(status().isPaymentRequired());
    assertThat(count()).isEqualTo(2);
  }

  @Test
  @DisplayName("Conflicto de idempotencia")
  void should_report_conflict_when_same_subject_changes_body() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    authorize(token, "one", "1").andExpect(status().isOk());
    authorize(token, "one", "2")
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.type").value("https://api.master-acdc.dev/problems/idempotency-conflict"));
    assertThat(count()).isEqualTo(1);
  }

  @Test
  @DisplayName("Misma clave de otro usuario")
  void should_authorize_independently_when_another_subject_uses_the_key() throws Exception {
    String first = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    String second = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    authorize(first, "same", "5000001").andExpect(status().isPaymentRequired());
    authorize(second, "same", "1").andExpect(status().isOk());
    assertThat(count()).isEqualTo(2);
  }

  @Test
  @DisplayName("Repetición concurrente conserva una sola autorización")
  void should_create_one_authorization_when_requests_are_concurrent() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    try (var executor = Executors.newFixedThreadPool(2)) {
      Future<Integer> first =
          executor.submit(
              () -> authorize(token, "concurrent", "1").andReturn().getResponse().getStatus());
      Future<Integer> second =
          executor.submit(
              () -> authorize(token, "concurrent", "1").andReturn().getResponse().getStatus());
      assertThat(first.get()).isEqualTo(200);
      assertThat(second.get()).isEqualTo(200);
    }
    assertThat(count()).isEqualTo(1);
  }

  @Test
  @DisplayName("Las peticiones inválidas no crean autorizaciones")
  void should_reject_when_key_or_body_is_invalid() throws Exception {
    String token = TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER");
    mvc.perform(
            post("/api/payments/authorizations")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":1,\"currency\":\"COP\"}"))
        .andExpect(status().isBadRequest());
    authorize(token, " ", "1").andExpect(status().isBadRequest());
    authorize(token, "key", "0").andExpect(status().isBadRequest());
    assertThat(count()).isZero();
  }

  private ResultActions authorize(String token, String key, String amount) throws Exception {
    return mvc.perform(
        post("/api/payments/authorizations")
            .header("Authorization", "Bearer " + token)
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"amount\":" + amount + ",\"currency\":\"COP\"}"));
  }

  private long count() {
    return jdbc.queryForObject(
        """
        SELECT count(*) FROM payments.authorizations
        """,
        Long.class);
  }
}
