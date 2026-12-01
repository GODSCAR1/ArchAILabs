package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import java.io.IOException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public final class PaymentsHttpInterceptor implements ClientHttpRequestInterceptor {
  private static final Logger LOG = LoggerFactory.getLogger(PaymentsHttpInterceptor.class);
  private static final Set<String> KNOWN_TYPES =
      Set.of(
          "https://api.master-acdc.dev/problems/payment-declined",
          "https://api.master-acdc.dev/problems/idempotency-conflict");
  private final ObjectMapper json;

  public PaymentsHttpInterceptor(ObjectMapper json) {
    this.json = json;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
      throw new IllegalStateException("Authenticated user JWT is required");
    }
    request.getHeaders().setBearerAuth(jwt.getToken().getTokenValue());
    var response = execution.execute(request, body);
    int status = response.getStatusCode().value();
    if (status == 402 || status == 409) {
      logDecline(response, status);
      throw new PaymentDeclinedResponse();
    }
    if (status >= 400) {
      response.close();
      throw new PaymentUnavailableException(
          new IllegalStateException("payment gateway HTTP error"));
    }
    return response;
  }

  private void logDecline(ClientHttpResponse response, int status) {
    try (response) {
      String type = type(response);
      if (type.isEmpty()) {
        LOG.warn("Payment authorization rejected: HTTP {}", status);
      } else {
        LOG.warn("Payment authorization rejected: HTTP {}, type {}", status, type);
      }
    }
  }

  private String type(ClientHttpResponse response) {
    try {
      var node = json.readTree(response.getBody());
      var type = node.path("type").asText("");
      return KNOWN_TYPES.contains(type) ? type : "";
    } catch (IOException | JacksonException failure) {
      return "";
    }
  }
}
