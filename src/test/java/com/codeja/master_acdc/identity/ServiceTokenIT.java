package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.ServiceTokens;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

class ServiceTokenIT extends IntegrationTest {
  @Autowired private ServiceTokens tokens;
  @Autowired private RSAKey key;
  @Autowired private MockMvc mvc;

  @Test
  @DisplayName("Token de servicio firmado para catálogo")
  void should_issue_signed_service_token_when_inventory_requests_one() throws Exception {
    var jwt = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build().decode(tokens.issue());
    assertThat(jwt.getIssuer()).hasToString("https://api.master-acdc.dev");
    assertThat(jwt.getSubject()).isEqualTo("ordering-service");
    assertThat(jwt.getAudience()).containsExactly("catalog-service");
    assertThat(jwt.getClaimAsStringList("roles")).isEqualTo(List.of("SERVICE"));
    assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()))
        .isEqualTo(Duration.ofMinutes(1));
    assertThat(jwt.getHeaders()).containsEntry("alg", "RS256");
  }

  @Test
  @DisplayName("Token de servicio no accede a pedidos")
  void should_reject_service_token_when_accessing_orders() throws Exception {
    mvc.perform(get("/api/orders").header("Authorization", "Bearer " + tokens.issue()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }
}
