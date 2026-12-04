package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.yaml.snakeyaml.Yaml;

class OpenApiExportIT extends IntegrationTest {
  @Autowired private MockMvc mvc;

  @Test
  @DisplayName("Exportación de los tres servicios")
  void should_export_contract_when_documentation_is_enabled() throws Exception {
    byte[] yaml =
        mvc.perform(
                get("http://localhost/v3/api-docs.yaml")
                    .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<String, Object> document = new Yaml().load(new String(yaml, StandardCharsets.UTF_8));
    assertThat(document).containsKey("openapi");
    Map<?, ?> paths = (Map<?, ?>) document.get("paths");
    assertThat(paths.containsKey("/internal/catalog/prices")).isTrue();
    assertThat(paths.containsKey("/internal/catalog/products")).isTrue();
    assertThat(paths.containsKey("/api/products")).isTrue();
    assertThat(paths.containsKey("/internal/catalog/stock")).isFalse();
    Map<?, ?> components = (Map<?, ?>) document.get("components");
    Map<?, ?> schemas = (Map<?, ?>) components.get("schemas");
    assertThat(schemas.containsKey("StockRequest")).isFalse();
    Files.write(Path.of("target", "openapi.yaml"), yaml);
  }

  @Test
  @DisplayName("Contrato idéntico entre ejecuciones independientes")
  void should_match_published_contract_when_generated_again() throws Exception {
    byte[] yaml =
        mvc.perform(
                get("http://localhost/v3/api-docs.yaml")
                    .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<String, Object> document = new Yaml().load(new String(yaml, StandardCharsets.UTF_8));
    assertThat(document.get("servers").toString())
        .isEqualTo("[{description=Generated server url, url=http://localhost}]");
    assertThat(yaml).isEqualTo(Files.readAllBytes(Path.of("api", "openapi.yaml")));
  }

  @Test
  @DisplayName("Importe obligatorio en la respuesta de precios")
  void should_require_numeric_amount_when_price_schema_is_inspected() throws Exception {
    byte[] yaml =
        mvc.perform(
                get("http://localhost/v3/api-docs.yaml")
                    .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<?, ?> document = new Yaml().load(new String(yaml, StandardCharsets.UTF_8));
    Map<?, ?> paths = (Map<?, ?>) document.get("paths");
    Map<?, ?> path = (Map<?, ?>) paths.get("/internal/catalog/prices");
    Map<?, ?> operation = (Map<?, ?>) path.get("get");
    Map<?, ?> responses = (Map<?, ?>) operation.get("responses");
    Map<?, ?> ok = (Map<?, ?>) responses.get("200");
    Map<?, ?> content = (Map<?, ?>) ok.get("content");
    Map<?, ?> media = (Map<?, ?>) content.get("application/json");
    Map<?, ?> schema = (Map<?, ?>) media.get("schema");
    Map<?, ?> items = (Map<?, ?>) schema.get("items");
    String reference = (String) items.get("$ref");
    Map<?, ?> components = (Map<?, ?>) document.get("components");
    Map<?, ?> schemas = (Map<?, ?>) components.get("schemas");
    Map<?, ?> price = (Map<?, ?>) schemas.get(reference.substring(reference.lastIndexOf('/') + 1));
    assertThat(((List<?>) price.get("required")).containsAll(List.of("id", "sku", "amount")))
        .isTrue();
    Map<?, ?> properties = (Map<?, ?>) price.get("properties");
    Map<?, ?> amount = (Map<?, ?>) properties.get("amount");
    assertThat(amount.get("type")).isEqualTo("integer");
  }
}
