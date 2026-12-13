package com.codeja.master_acdc;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Guarda el traceId del span del servidor en la petición: los advice, la seguridad y el dispatch de
 * error lo leen aunque el scope original ya haya terminado (lab S26).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public final class TraceIdFilter extends OncePerRequestFilter {
  private final ObjectProvider<Tracer> tracer;

  public TraceIdFilter(ObjectProvider<Tracer> tracer) {
    this.tracer = tracer;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Tracer value = tracer.getIfAvailable();
    if (value != null) {
      Span span = value.currentSpan();
      if (span != null && !span.isNoop()) {
        request.setAttribute(TraceId.ATTRIBUTE, span.context().traceId());
      }
    }
    chain.doFilter(request, response);
  }
}
