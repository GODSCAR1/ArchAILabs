package com.codeja.master_acdc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

class CatalogProductLookupIT extends IntegrationTest {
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
                    .content("{\"name\":\"Product\",\"price\":100,\"sku\":\"LOOKUP-1\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    id =
        UUID.fromString(
            json.readTree(response.getResponse().getContentAsString()).get("id").asString());
  }

  @Test
  @DisplayName("Productos existentes y ausentes")
  void should_return_existing_products_when_ids_include_unknown_product() throws Exception {
    mvc.perform(
            get("/internal/catalog/products")
                .param("ids", id.toString(), UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(id.toString()))
        .andExpect(jsonPath("$[0].sku").value("LOOKUP-1"))
        .andExpect(jsonPath("$[0].name").value("Product"));
  }

  @Test
  @DisplayName("Ningún producto encontrado")
  void should_return_empty_when_ids_are_unknown() throws Exception {
    mvc.perform(
            get("/internal/catalog/products")
                .param("ids", UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
  }
}
