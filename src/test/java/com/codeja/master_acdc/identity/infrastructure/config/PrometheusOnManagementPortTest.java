package com.codeja.master_acdc.identity.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * Lab S26: /actuator/prometheus solo es anónimo cuando la petición entra por el puerto de gestión
 * ({@code local.management.port}). Por el puerto principal, con otra ruta o sin servidor de gestión
 * propio, el matcher no coincide y la petición sigue las reglas de siempre.
 */
class PrometheusOnManagementPortTest {
  @ParameterizedTest(name = "{0} {1} por el puerto {2} (gestión: {3}) → {4}")
  @CsvSource(
      nullValues = "-",
      value = {
        "GET, /actuator/prometheus, 8081, 8081, true",
        "GET, /actuator/prometheus, 8080, 8081, false",
        "GET, /actuator/prometheus, 8080, -, false",
        "GET, /actuator/health, 8081, 8081, false",
        "POST, /actuator/prometheus, 8081, 8081, false"
      })
  @DisplayName("Prometheus anónimo solo por el puerto de gestión")
  void should_match_only_prometheus_get_when_request_enters_through_management_port(
      String method, String path, int port, String managementPort, boolean expected) {
    var environment = new MockEnvironment();
    if (managementPort != null) {
      environment.setProperty("local.management.port", managementPort);
    }
    var request = new MockHttpServletRequest(method, path);
    request.setLocalPort(port);

    var matcher = HttpSecurityConfiguration.prometheusOnManagementPort(environment);

    assertThat(matcher.matches(request)).isEqualTo(expected);
  }
}
