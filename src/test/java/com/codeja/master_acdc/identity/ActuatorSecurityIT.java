package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ActuatorSecurityIT extends AuthHttpSupport {
  @Test
  @DisplayName("Basic de operaciones no autentica la API")
  void should_challenge_bearer_when_ops_basic_requests_api() throws Exception {
    problem(
            get("/api/orders")
                .secure(true)
                .param("status", "PAID")
                .with(httpBasic("identity-test-ops", "test-ops-password")),
            401,
            "unauthorized")
        .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")));
  }

  @Test
  @DisplayName("Error bearer conserva challenge y formato")
  void should_challenge_bearer_when_invalid_bearer_requests_api() throws Exception {
    problem(
            get("/api/orders")
                .secure(true)
                .param("status", "PAID")
                .header("Authorization", "Bearer not-a-token"),
            401,
            "unauthorized")
        .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")));
  }

  @Test
  @DisplayName("Error CSRF conserva formato de problema")
  void should_return_problem_when_logout_lacks_csrf() throws Exception {
    var before = jdbc.queryForList("select * from refresh_token order by id");
    problem(post("/api/auth/logout").secure(true), 403, "forbidden");
    assertThat(jdbc.queryForList("select * from refresh_token order by id")).isEqualTo(before);
  }
}
