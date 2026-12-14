package com.codeja.master_acdc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;

/**
 * Colector OTLP/HTTP mínimo en loopback (lab S26): responde 200 y guarda cada cuerpo con su ruta
 * para comprobar qué exporta el servicio sin depender de Jaeger ni de Loki.
 */
final class OtlpCollectorStub {
  private final HttpServer server;
  private final List<Received> received = new CopyOnWriteArrayList<>();

  private OtlpCollectorStub(HttpServer server) {
    this.server = server;
  }

  static OtlpCollectorStub start() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      OtlpCollectorStub collector = new OtlpCollectorStub(server);
      server.createContext("/", collector::record);
      server.start();
      return collector;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  String url(String path) {
    return "http://localhost:" + server.getAddress().getPort() + path;
  }

  void stop() {
    server.stop(0);
  }

  List<byte[]> bodies(String path) {
    return received.stream().filter(r -> r.path().equals(path)).map(Received::body).toList();
  }

  private void record(HttpExchange exchange) throws IOException {
    try (exchange;
        InputStream body = body(exchange)) {
      received.add(new Received(exchange.getRequestURI().getPath(), body.readAllBytes()));
      exchange.sendResponseHeaders(200, -1);
    }
  }

  private static InputStream body(HttpExchange exchange) throws IOException {
    InputStream body = exchange.getRequestBody();
    String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
    return "gzip".equalsIgnoreCase(encoding) ? new GZIPInputStream(body) : body;
  }

  private record Received(String path, byte[] body) {}
}
