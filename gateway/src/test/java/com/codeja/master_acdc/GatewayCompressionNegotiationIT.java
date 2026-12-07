package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.http.Request;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayCompressionNegotiationIT extends IntegrationTest {
  @BeforeEach
  void resetOrdering() {
    ORDERING.resetRequests();
  }

  @Test
  @DisplayName("La compresión la negocian cliente y servicio, no el proxy")
  void should_negotiate_compression_between_client_and_service_when_proxying() throws Exception {
    var body =
        """
        {"id":"00000000-0000-0000-0000-000000000001","status":"PENDING","lines":[{"productId":"A01","quantity":2}]}
        """;
    ORDERING.stubFor(
        any(urlPathEqualTo("/api/orders"))
            .willReturn(
                aResponse()
                    .withStatus(202)
                    .withHeader("Content-Type", "application/json")
                    .withHeader("ETag", "\"1\"")
                    .withBody(body)));
    var token = token();

    var identity = send(token, false);
    assertThat(identity.statusCode()).isEqualTo(202);
    assertThat(identity.headers().firstValue("Content-Encoding")).isEmpty();
    assertThat(identity.headers().firstValue("ETag")).hasValue("\"1\"");
    assertThat(new String(identity.body(), StandardCharsets.UTF_8)).isEqualTo(body);
    assertThat(forwardedRequest().getHeader("Accept-Encoding")).isNull();

    ORDERING.resetRequests();
    var compressed = send(token, true);
    assertThat(compressed.statusCode()).isEqualTo(202);
    assertThat(compressed.headers().firstValue("Content-Encoding")).hasValue("gzip");
    assertThat(compressed.headers().firstValue("ETag")).hasValue("\"1--gzip\"");
    assertThat(gunzip(compressed.body())).isEqualTo(body);
    ORDERING.verify(
        1,
        postRequestedFor(urlPathEqualTo("/api/orders"))
            .withHeader("Accept-Encoding", equalTo("gzip")));
  }

  private Request forwardedRequest() {
    return ORDERING.getAllServeEvents().stream()
        .map(event -> event.getRequest())
        .filter(request -> "POST".equals(request.getMethod().getName()))
        .filter(request -> "/api/orders".equals(request.getUrl()))
        .findFirst()
        .orElseThrow();
  }

  private HttpResponse<byte[]> send(String token, boolean gzip) throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString("{}"));
    if (gzip) {
      builder.header("Accept-Encoding", "gzip");
    }
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .build()
        .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  private static String gunzip(byte[] body) throws Exception {
    try (var stream = new GZIPInputStream(new ByteArrayInputStream(body))) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String token() throws Exception {
    return GatewaySecurityMatrixIT.signed(
        KEY,
        "https://api.master-acdc.dev",
        "master-acdc-api",
        Instant.parse("2100-01-01T00:00:00Z"));
  }
}
