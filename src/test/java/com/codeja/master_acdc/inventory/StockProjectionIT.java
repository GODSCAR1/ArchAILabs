package com.codeja.master_acdc.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.StockProjection;
import com.nimbusds.jose.jwk.RSAKey;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestClientException;

class StockProjectionIT extends IntegrationTest {
  @Autowired private StockProjection projection;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RSAKey key;

  @Test
  @DisplayName("Publicación de saldos y ceros con token de servicio")
  void should_publish_balances_when_some_products_have_no_stock() throws Exception {
    UUID known = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, ?)", known, 7);
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(204)));

    projection.publish(List.of(known, missing));

    wiremock()
        .verifyThat(
            1,
            putRequestedFor(urlEqualTo("/internal/catalog/stock"))
                .withRequestBody(
                    equalToJson(
                        "[{\"productId\":\""
                            + known
                            + "\",\"available\":7},{\"productId\":\""
                            + missing
                            + "\",\"available\":0}]")));
    var requests = wiremock().find(putRequestedFor(urlEqualTo("/internal/catalog/stock")));
    String authorization = requests.getFirst().getHeader("Authorization");
    assertThat(authorization).startsWith("Bearer ");
    var jwt =
        NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey())
            .build()
            .decode(authorization.substring(7));
    assertThat(jwt.getAudience()).containsExactly("catalog-service");
    assertThat(jwt.getClaimAsStringList("roles")).containsExactly("SERVICE");
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, known))
        .isEqualTo(7);
  }

  @Test
  @DisplayName("La publicación informa el fallo del catálogo")
  void should_propagate_error_when_catalog_is_unavailable() {
    wiremock()
        .register(
            put(urlEqualTo("/internal/catalog/stock")).willReturn(aResponse().withStatus(503)));
    assertThatThrownBy(() -> projection.publish(List.of(UUID.randomUUID())))
        .isInstanceOf(RestClientException.class);
  }
}
