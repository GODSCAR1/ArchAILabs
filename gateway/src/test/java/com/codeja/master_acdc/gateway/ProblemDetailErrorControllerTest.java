package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.RequestDispatcher;
import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** Lab S26: el dispatch de error del gateway responde ProblemDetail con traza y sin detalles. */
class ProblemDetailErrorControllerTest {
  private final ProblemDetailErrorController controller = new ProblemDetailErrorController();

  @Test
  @DisplayName("Un error conocido conserva su estado, su ruta y el traceId")
  void should_keep_status_path_and_trace_id_when_error_is_known() {
    var request = new MockHttpServletRequest();
    request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/nada");
    request.setAttribute(TraceId.ATTRIBUTE, "4bf92f3577b34da6a3ce929d0e0e4736");

    var response = controller.getError(request);

    assertThat(response.getStatusCode().value()).isEqualTo(404);
    ProblemDetail problem = response.getBody();
    assertThat(problem).isNotNull();
    assertThat(problem.getDetail()).isEqualTo("Not Found");
    assertThat(problem.getType()).isEqualTo(URI.create("about:blank"));
    assertThat(problem.getInstance()).isEqualTo(URI.create("/api/nada"));
    assertThat(problem.getProperties())
        .containsEntry("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
  }

  @Test
  @DisplayName("Sin estado o con un estado desconocido responde 500 sin detalles internos")
  void should_answer_internal_error_when_status_is_missing_or_unknown() {
    var missing = new MockHttpServletRequest();
    var unknown = new MockHttpServletRequest();
    unknown.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 999);

    assertInternalError(controller.postError(missing));
    assertInternalError(controller.putError(unknown));
    assertThat(controller.patchError(missing).getStatusCode().value()).isEqualTo(500);
    assertThat(controller.deleteError(missing).getStatusCode().value()).isEqualTo(500);
  }

  private static void assertInternalError(ResponseEntity<ProblemDetail> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(500);
    ProblemDetail problem = response.getBody();
    assertThat(problem).isNotNull();
    assertThat(problem.getDetail()).isEqualTo("Internal server error");
    assertThat(problem.getInstance()).isNull();
  }
}
