package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
                    .header(
                        "Authorization",
                        "Bearer " + TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<String, Object> document = new Yaml().load(new String(yaml, StandardCharsets.UTF_8));
    assertThat(document).containsKey("openapi");
    assertThat(((Map<?, ?>) document.get("paths")).containsKey("/api/payments/authorizations"))
        .isTrue();
    Files.write(Path.of("target", "openapi.yaml"), yaml);
  }

  @Test
  @DisplayName("Contrato idéntico entre ejecuciones independientes")
  void should_match_published_contract_when_generated_again() throws Exception {
    byte[] yaml =
        mvc.perform(
                get("http://localhost/v3/api-docs.yaml")
                    .header(
                        "Authorization",
                        "Bearer " + TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER")))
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
  @DisplayName("Estado obligatorio en la respuesta de pagos")
  void should_require_status_when_success_schema_is_inspected() throws Exception {
    byte[] yaml =
        mvc.perform(
                get("http://localhost/v3/api-docs.yaml")
                    .header(
                        "Authorization",
                        "Bearer " + TestTokens.issue(UUID.randomUUID().toString(), "CUSTOMER")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<?, ?> document = new Yaml().load(new String(yaml, StandardCharsets.UTF_8));
    Map<?, ?> paths = (Map<?, ?>) document.get("paths");
    Map<?, ?> path = (Map<?, ?>) paths.get("/api/payments/authorizations");
    Map<?, ?> operation = (Map<?, ?>) path.get("post");
    Map<?, ?> responses = (Map<?, ?>) operation.get("responses");
    Map<?, ?> ok = (Map<?, ?>) responses.get("200");
    Map<?, ?> content = (Map<?, ?>) ok.get("content");
    Map<?, ?> media = (Map<?, ?>) content.get("application/json");
    Map<?, ?> schema = (Map<?, ?>) media.get("schema");
    String reference = (String) schema.get("$ref");
    Map<?, ?> components = (Map<?, ?>) document.get("components");
    Map<?, ?> schemas = (Map<?, ?>) components.get("schemas");
    Map<?, ?> payment =
        (Map<?, ?>) schemas.get(reference.substring(reference.lastIndexOf('/') + 1));
    assertThat(((List<?>) payment.get("required")).contains("status")).isTrue();
  }
}
