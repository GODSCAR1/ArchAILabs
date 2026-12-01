package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.json.JsonMapper;

class GatewayProblemsTest {
  @ParameterizedTest
  @MethodSource("transportFailures")
  void should_classify_transport_when_cause_is_known(IOException cause, int status) {
    var failure = new ResourceAccessException("internal", new IOException("wrapper", cause));
    var problem =
        new GatewayTransportProblems()
            .handleTransport(failure, new MockHttpServletRequest("GET", "/api/products/SKU-1"));
    assertThat(problem.getStatus()).isEqualTo(status);
    assertThat(problem.getInstance()).hasToString("/api/products/SKU-1");
    assertThat(problem.getType().toString())
        .endsWith(status == 504 ? "/gateway-timeout" : "/service-unavailable");
    assertThat(problem.getDetail()).doesNotContain("internal", "wrapper");
  }

  private static Stream<Arguments> transportFailures() {
    return Stream.of(
        Arguments.of(new HttpTimeoutException("timeout"), 504),
        Arguments.of(new SocketTimeoutException("timeout"), 504),
        Arguments.of(new ConnectException("failed"), 503),
        Arguments.of(new UnknownHostException("failed"), 503),
        Arguments.of(new SocketException("failed"), 503),
        Arguments.of(new EOFException("failed"), 503));
  }

  @Test
  void should_propagate_exception_when_transport_cause_is_unknown() {
    var failure = new ResourceAccessException("internal", new IOException("unclassified"));
    assertThatThrownBy(
            () ->
                new GatewayTransportProblems()
                    .handleTransport(failure, new MockHttpServletRequest()))
        .isSameAs(failure);
  }

  @Test
  void should_return_problem_when_authentication_fails() throws Exception {
    var response = new MockHttpServletResponse();
    new GatewaySecurity.UnauthorizedEntryPoint(JsonMapper.builder().build())
        .commence(
            new MockHttpServletRequest("POST", "/api/orders"),
            response,
            new BadCredentialsException("invalid"));
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
    assertThat(response.getContentType()).isEqualTo("application/problem+json");
    assertThat(response.getContentAsString())
        .contains(
            "https://api.master-acdc.dev/problems/unauthorized",
            "\"status\":401",
            "\"instance\":\"/api/orders\"");
  }
}
