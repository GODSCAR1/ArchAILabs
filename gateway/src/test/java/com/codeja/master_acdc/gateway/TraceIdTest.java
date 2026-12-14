package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Lab S26: el traceId del span del servidor llega a los ProblemDetail locales del gateway. */
class TraceIdTest {
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @AfterEach
  void clearRequestContext() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  @DisplayName("El filtro guarda el traceId del span activo")
  void should_store_trace_id_when_server_span_is_active() throws Exception {
    var request = filter(tracer(span(false)));

    assertThat(request.getAttribute(TraceId.ATTRIBUTE)).isEqualTo(TRACE_ID);
  }

  @Test
  @DisplayName("Sin trazador, sin span o con un span vacío no se inventa traceId")
  void should_not_store_trace_id_when_there_is_no_real_span() throws Exception {
    assertThat(filter(null).getAttribute(TraceId.ATTRIBUTE)).isNull();
    assertThat(filter(tracer(null)).getAttribute(TraceId.ATTRIBUTE)).isNull();
    assertThat(filter(tracer(span(true))).getAttribute(TraceId.ATTRIBUTE)).isNull();
  }

  @Test
  @DisplayName("El problema lleva el traceId de la petición en curso")
  void should_add_trace_id_when_request_has_one() {
    var request = new MockHttpServletRequest();
    request.setAttribute(TraceId.ATTRIBUTE, TRACE_ID);
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    var fromContext = ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS);
    var fromRequest = ProblemDetail.forStatus(HttpStatus.UNAUTHORIZED);

    TraceId.add(fromContext);
    TraceId.add(fromRequest, request);

    assertThat(fromContext.getProperties()).containsEntry("traceId", TRACE_ID);
    assertThat(fromRequest.getProperties()).containsEntry("traceId", TRACE_ID);
  }

  @Test
  @DisplayName("Sin traceId en la petición el problema no lleva el campo")
  void should_leave_problem_untouched_when_request_has_no_trace_id() {
    var outsideRequest = ProblemDetail.forStatus(HttpStatus.BAD_GATEWAY);
    var withoutTrace = ProblemDetail.forStatus(HttpStatus.BAD_GATEWAY);
    var request = new MockHttpServletRequest();

    TraceId.add(outsideRequest);
    TraceId.add(withoutTrace, request);
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    TraceId.add(withoutTrace);

    assertThat(outsideRequest.getProperties()).isNull();
    assertThat(withoutTrace.getProperties()).isNull();
  }

  private static MockHttpServletRequest filter(Tracer tracer) throws Exception {
    @SuppressWarnings("unchecked")
    ObjectProvider<Tracer> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(tracer);
    var request = new MockHttpServletRequest("GET", "/api/products");
    new TraceIdFilter(provider)
        .doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    return request;
  }

  private static Tracer tracer(Span span) {
    Tracer tracer = mock(Tracer.class);
    when(tracer.currentSpan()).thenReturn(span);
    return tracer;
  }

  private static Span span(boolean noop) {
    Span span = mock(Span.class);
    when(span.isNoop()).thenReturn(noop);
    TraceContext context = mock(TraceContext.class);
    when(context.traceId()).thenReturn(TRACE_ID);
    when(span.context()).thenReturn(context);
    return span;
  }
}
