package com.codeja.master_acdc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

class ContractNegotiationIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper json;

  @Test
  @DisplayName("Consulta de precios con representación compatible")
  void should_return_same_prices_when_accept_is_compatible() throws Exception {
    var created =
        mvc.perform(
                post("/api/products")
                    .header("Authorization", "Bearer " + TestTokens.issue("CATALOG_MANAGER"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Product\",\"price\":100,\"sku\":\"CONTRACT-1\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    String id = json.readTree(created.getResponse().getContentAsString()).get("id").asString();
    for (String accept : new String[] {"application/json", "*/*", ""}) {
      var request =
          get("/internal/catalog/prices")
              .param("ids", id)
              .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER"));
      if (!accept.isEmpty()) {
        request.header("Accept", accept);
      }
      mvc.perform(request)
          .andExpect(status().isOk())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
          .andExpect(jsonPath("$.length()").value(1))
          .andExpect(jsonPath("$[0].id").value(id))
          .andExpect(jsonPath("$[0].sku").value("CONTRACT-1"))
          .andExpect(jsonPath("$[0].amount").value(100));
    }
  }
}
