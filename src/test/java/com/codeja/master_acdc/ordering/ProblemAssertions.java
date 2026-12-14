package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import org.skyscreamer.jsonassert.Customization;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.comparator.CustomComparator;
import org.springframework.http.HttpStatus;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonComparator;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Contrato de los ProblemDetail de la API de pedidos (caracterización). Lab S26: cada problema
 * lleva el traceId de su petición; su valor cambia en cada ejecución, así que se exige su formato
 * W3C (32 hexadecimales) y el resto del cuerpo se compara exacto.
 */
final class ProblemAssertions {
  private static final JsonComparator ANY_TRACE_ID =
      JsonAssert.comparator(
          new CustomComparator(
              JSONCompareMode.STRICT, new Customization("traceId", (actual, expected) -> true)));

  private ProblemAssertions() {}

  static void assertProblem(
      MvcTestResult result, int status, String slug, String detail, String path) {
    String title = HttpStatus.valueOf(status).getReasonPhrase();
    assertThat(result).hasStatus(status);
    assertThat(result).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
    assertThat(result)
        .bodyJson()
        .isEqualTo(
            """
            {"type":"https://api.master-acdc.dev/problems/%s","title":"%s","status":%d,
             "detail":"%s","instance":"%s","traceId":"*"}
            """
                .formatted(slug, title, status, detail, path),
            ANY_TRACE_ID);
  }
}
