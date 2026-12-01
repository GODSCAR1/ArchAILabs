package com.codeja.master_acdc.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class GatewayIdentityHeadersFilter extends OncePerRequestFilter {
  private static final Set<String> BLOCKED =
      Set.of(
          "x-customer-id",
          "x-user-id",
          "x-user",
          "x-username",
          "x-authenticated-user",
          "x-principal",
          "x-role",
          "x-roles",
          "x-authorities",
          "x-permissions",
          "x-forwarded-user",
          "x-forwarded-email",
          "x-forwarded-roles");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(new SanitizedRequest(request), response);
  }

  private static boolean blocked(String name) {
    var normalized = name.toLowerCase(Locale.ROOT);
    return BLOCKED.contains(normalized) || normalized.startsWith("x-auth-request-");
  }

  private static final class SanitizedRequest extends HttpServletRequestWrapper {
    private SanitizedRequest(HttpServletRequest request) {
      super(request);
    }

    @Override
    public String getHeader(String name) {
      return blocked(name) ? null : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      return blocked(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
      return Collections.enumeration(
          Collections.list(super.getHeaderNames()).stream()
              .filter(name -> !blocked(name))
              .toList());
    }
  }
}
