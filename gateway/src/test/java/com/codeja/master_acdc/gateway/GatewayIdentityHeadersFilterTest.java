package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class GatewayIdentityHeadersFilterTest {
  @Test
  void should_hide_identity_headers_when_read_through_any_view() throws Exception {
    var blocked =
        List.of(
            "X-Customer-Id",
            "X-User-Id",
            "X-User",
            "X-Username",
            "X-Authenticated-User",
            "X-Principal",
            "X-Role",
            "X-Roles",
            "X-Authorities",
            "X-Permissions",
            "X-Auth-Request-User",
            "X-Forwarded-User",
            "X-Forwarded-Email",
            "X-Forwarded-Roles");
    var original = new MockHttpServletRequest();
    blocked.forEach(name -> original.addHeader(name, "untrusted"));
    original.addHeader("Authorization", "Bearer value");
    original.addHeader("Cookie", "session=value");
    original.addHeader("X-XSRF-TOKEN", "value");
    var captured = new AtomicReference<HttpServletRequest>();
    new GatewayIdentityHeadersFilter()
        .doFilter(
            original,
            new MockHttpServletResponse(),
            (request, response) -> captured.set((HttpServletRequest) request));
    var request = captured.get();
    for (var name : blocked) {
      assertThat(request.getHeader(name.toUpperCase(java.util.Locale.ROOT))).isNull();
      assertThat(Collections.list(request.getHeaders(name))).isEmpty();
    }
    assertThat(Collections.list(request.getHeaderNames()))
        .containsExactlyInAnyOrder("Authorization", "Cookie", "X-XSRF-TOKEN");
    assertThat(request.getHeader("Authorization")).isEqualTo("Bearer value");
    assertThat(request.getHeader("Cookie")).isEqualTo("session=value");
    assertThat(request.getHeader("X-XSRF-TOKEN")).isEqualTo("value");
  }
}
