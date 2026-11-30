package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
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
        mvc.perform(get("http://localhost/v3/api-docs.yaml"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<String, Object> document =
        new Yaml().load(new String(yaml, java.nio.charset.StandardCharsets.UTF_8));
    assertThat(document).containsKey("openapi");
    assertThat(((Map<?, ?>) document.get("paths")).containsKey("/api/orders")).isTrue();
    Files.write(Path.of("target", "openapi.yaml"), yaml);
  }

  @Test
  @DisplayName("Contrato idéntico entre ejecuciones independientes")
  void should_match_published_contract_when_generated_again() throws Exception {
    byte[] yaml =
        mvc.perform(get("http://localhost/v3/api-docs.yaml"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    Map<String, Object> document =
        new Yaml().load(new String(yaml, java.nio.charset.StandardCharsets.UTF_8));
    assertThat(document.get("servers").toString())
        .isEqualTo("[{description=Generated server url, url=http://localhost}]");
    assertThat(yaml).isEqualTo(Files.readAllBytes(Path.of("api", "openapi.yaml")));
  }
}
