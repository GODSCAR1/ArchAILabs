package com.codeja.master_acdc.gateway;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * Errores que llegan al dispatch de error: ProblemDetail con el traceId y sin detalles internos.
 * Es el manejador de /error (como el BasicErrorController de Boot), no una API del gateway: por
 * eso es un @Controller y el gateway sigue sin contrato OpenAPI propio. ResponseEntity escribe el
 * cuerpo.
 */
@Controller
public class ProblemDetailErrorController implements ErrorController {
  private static final String ERROR_PATH = "${server.error.path:${error.path:/error}}";

  @GetMapping(ERROR_PATH)
  ResponseEntity<ProblemDetail> getError(HttpServletRequest request) {
    return error(request);
  }

  @PostMapping(ERROR_PATH)
  ResponseEntity<ProblemDetail> postError(HttpServletRequest request) {
    return error(request);
  }

  @PutMapping(ERROR_PATH)
  ResponseEntity<ProblemDetail> putError(HttpServletRequest request) {
    return error(request);
  }

  @PatchMapping(ERROR_PATH)
  ResponseEntity<ProblemDetail> patchError(HttpServletRequest request) {
    return error(request);
  }

  @DeleteMapping(ERROR_PATH)
  ResponseEntity<ProblemDetail> deleteError(HttpServletRequest request) {
    return error(request);
  }

  private static ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
    int status = status(request);
    HttpStatus httpStatus = HttpStatus.resolve(status);
    if (httpStatus == null) {
      httpStatus = HttpStatus.INTERNAL_SERVER_ERROR;
    }
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            httpStatus,
            httpStatus == HttpStatus.INTERNAL_SERVER_ERROR
                ? "Internal server error"
                : httpStatus.getReasonPhrase());
    problem.setType(URI.create("about:blank"));
    Object path = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
    if (path instanceof String uri) {
      problem.setInstance(URI.create(uri));
    }
    TraceId.add(problem, request);
    return ResponseEntity.status(httpStatus).body(problem);
  }

  private static int status(HttpServletRequest request) {
    Object value = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
    return value instanceof Integer code ? code : 500;
  }
}
