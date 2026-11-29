package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

class CatalogInternalIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper json;
  private UUID id;

  @BeforeEach
  void create_product() throws Exception {
    var response =
        mvc.perform(
                post("/api/products")
                    .header("Authorization", "Bearer " + TestTokens.issue("CATALOG_MANAGER"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Product\",\"price\":100,\"sku\":\"INTERNAL-1\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    id =
        UUID.fromString(
            json.readTree(response.getResponse().getContentAsString()).get("id").asString());
  }

  @Test
  @DisplayName("Consulta parcial de precios")
  void should_return_only_existing_prices_when_ids_include_unknown_product() throws Exception {
    mvc.perform(
            get("/internal/catalog/prices")
                .param("ids", id.toString(), UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(id.toString()))
        .andExpect(jsonPath("$[0].sku").value("INTERNAL-1"))
        .andExpect(jsonPath("$[0].amount").value(100));
  }

  @Test
  @DisplayName("Consulta de precios sin autenticación")
  void should_reject_price_query_when_token_is_missing() throws Exception {
    mvc.perform(get("/internal/catalog/prices").param("ids", id.toString()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  @Test
  @DisplayName("Proyección de stock autenticada")
  void should_update_available_stock_when_service_projects_it() throws Exception {
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
    project(TestTokens.issueService(), stock(id, 7)).andExpect(status().isNoContent());
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(7));
  }

  @Test
  @DisplayName("Proyección de stock sin permiso")
  void should_reject_stock_projection_when_user_token_is_used() throws Exception {
    project(TestTokens.issue("ADMIN"), stock(id, 7))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
  }

  @Test
  @DisplayName("Proyección de stock sin autenticación")
  void should_reject_stock_projection_when_token_is_missing() throws Exception {
    mvc.perform(
            put("/internal/catalog/stock")
                .contentType(MediaType.APPLICATION_JSON)
                .content(stock(id, 7)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  @Test
  @DisplayName("Proyección ignora productos desconocidos")
  void should_update_known_product_when_projection_includes_unknown_product() throws Exception {
    String payload = "[" + stockEntry(id, 5) + "," + stockEntry(UUID.randomUUID(), 9) + "]";
    project(TestTokens.issueService(), payload).andExpect(status().isNoContent());
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(5));
  }

  @Test
  @DisplayName("Token de servicio no accede como usuario a catálogo")
  void should_reject_price_query_when_service_token_is_used() throws Exception {
    var result =
        mvc.perform(
                get("/internal/catalog/prices")
                    .param("ids", id.toString())
                    .header("Authorization", "Bearer " + TestTokens.issueService()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(403);
  }

  private org.springframework.test.web.servlet.ResultActions project(String token, String payload)
      throws Exception {
    return mvc.perform(
        put("/internal/catalog/stock")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(payload));
  }

  private static String stock(UUID id, int available) {
    return "[" + stockEntry(id, available) + "]";
  }

  private static String stockEntry(UUID id, int available) {
    return "{\"productId\":\"" + id + "\",\"available\":" + available + "}";
  }
}
