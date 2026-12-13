package com.codeja.master_acdc;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ProblemDetail;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Identificador de la petición para los ProblemDetail. Lo captura TraceIdFilter dentro del span del
 * servidor y sobrevive al dispatch de error (lab S26).
 */
public final class TraceId {
  public static final String ATTRIBUTE = "com.codeja.master_acdc.traceId";

  private TraceId() {}

  public static void add(ProblemDetail problem) {
    String traceId = current();
    if (traceId != null) {
      problem.setProperty("traceId", traceId);
    }
  }

  public static void add(ProblemDetail problem, HttpServletRequest request) {
    Object traceId = request.getAttribute(ATTRIBUTE);
    if (traceId instanceof String value) {
      problem.setProperty("traceId", value);
    }
  }

  private static String current() {
    RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
    if (attributes instanceof ServletRequestAttributes servlet) {
      Object traceId = servlet.getRequest().getAttribute(ATTRIBUTE);
      if (traceId instanceof String value) {
        return value;
      }
    }
    return null;
  }
}
