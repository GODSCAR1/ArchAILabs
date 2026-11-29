package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import feign.Response;
import feign.codec.ErrorDecoder;
import java.io.IOException;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

final class PaymentsErrorDecoder implements ErrorDecoder {
  private static final Set<String> KNOWN_TYPES =
      Set.of(
          "https://api.master-acdc.dev/problems/payment-declined",
          "https://api.master-acdc.dev/problems/idempotency-conflict");
  private final ObjectMapper json;
  private final ErrorDecoder fallback = new ErrorDecoder.Default();

  PaymentsErrorDecoder(ObjectMapper json) {
    this.json = json;
  }

  @Override
  public Exception decode(String methodKey, Response response) {
    if (response.status() == 402 || response.status() == 409) {
      return new PaymentDeclinedResponse(response.status(), type(response));
    }
    return fallback.decode(methodKey, response);
  }

  private String type(Response response) {
    if (response.body() == null) {
      return "";
    }
    try (var body = response.body().asInputStream()) {
      var node = json.readTree(body);
      var type = node.path("type").asText("");
      return KNOWN_TYPES.contains(type) ? type : "";
    } catch (IOException | JacksonException failure) {
      return "";
    }
  }
}
