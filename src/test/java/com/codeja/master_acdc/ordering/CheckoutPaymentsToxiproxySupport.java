package com.codeja.master_acdc.ordering;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

/**
 * Proxy Toxiproxy por test entre el participante real de Pagos y la pasarela simulada. El
 * contenedor vive solo lo que dura el test, fuera de la infraestructura común protegida, y el
 * oráculo monetario sigue leyendo el diario de WireMock directo (el proxy puede estar cortado).
 */
abstract class CheckoutPaymentsToxiproxySupport extends CheckoutFailurePathsSupport {
  private static final String IMAGE = "ghcr.io/shopify/toxiproxy:2.13.0";
  private static final String PROXY = "payment_gateway";
  // Acceso al host de Testcontainers: el puerto publicado de WireMock vive en la máquina
  // anfitriona.
  private static final String HOST = "host.docker.internal";
  private static final int PROXY_PORT = 8666;
  private static final String EVALUABLE_RESILIENCE_JSON =
      "{\"resilience4j\":{\"circuitbreaker\":{\"instances\":{\"paymentGateway\":"
          + "{\"minimum-number-of-calls\":5,\"sliding-window-size\":10,"
          + "\"wait-duration-in-open-state\":\"1s\"}}}}}";

  private ToxiproxyContainer toxiproxy;
  private Proxy proxy;

  @BeforeEach
  void start_toxiproxy() {
    toxiproxy = new ToxiproxyContainer(IMAGE).withExtraHost(HOST, "host-gateway");
    toxiproxy.start();
    try {
      proxy =
          new ToxiproxyClient(toxiproxy.getHost(), toxiproxy.getControlPort())
              .createProxy(
                  PROXY,
                  "0.0.0.0:" + PROXY_PORT,
                  HOST + ":" + wiremockContainer.getMappedPort(8080));
    } catch (IOException failure) {
      throw new IllegalStateException("No pude crear el proxy de la pasarela", failure);
    }
  }

  @AfterEach
  void stop_toxiproxy() {
    if (participant != null) {
      participant.close();
      participant = null;
    }
    if (toxiproxy != null) {
      toxiproxy.stop();
      toxiproxy = null;
      proxy = null;
    }
  }

  Proxy proxy() {
    return proxy;
  }

  @Override
  protected String paymentGatewayUrl() {
    return "http://" + toxiproxy.getHost() + ":" + toxiproxy.getMappedPort(PROXY_PORT);
  }

  @Override
  protected String resilienceApplicationJson() {
    return EVALUABLE_RESILIENCE_JSON;
  }
}
