package com.codeja.master_acdc.inventory.infrastructure.adapters.in.web;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

class StockReservationConcurrencyIT extends IntegrationTest {

  private static final String STOCK_BUSY_TYPE = "https://api.master-acdc.dev/problems/stock-busy";
  private static final String INSUFFICIENT_STOCK_TYPE =
      "https://api.master-acdc.dev/problems/insufficient-stock";
  private static final UUID PRODUCT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @LocalServerPort int port;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired DataSource dataSource;
  @Autowired AccessTokenIssuer accessTokenIssuer;

  // Lab S12: la reserva HTTP exige JWT y stock:reserve (CATALOG_MANAGER). Bearer real firmado por
  // la misma clave que valida la API
  // (HttpClient contra RANDOM_PORT no admite jwt() de MockMvc). Las cantidades no cambian.
  private String bearer;

  @BeforeEach
  void setUp() {
    jdbcTemplate.update("delete from stock");
    jdbcTemplate.update("insert into stock (product_id, available) values (?, ?)", PRODUCT_ID, 30);
    // Lab S12 (versión de sesión): cuenta CATALOG_MANAGER persistida para que el validador de sv
    // pueda resolver su versión, y clave de Redis precalentada con una petición autenticada (403
    // sin efectos) para que las 50 reservas no compitan por reconstruirla.
    bearer = OrderBearer.issue(jdbcTemplate, accessTokenIssuer, null, "CATALOG_MANAGER");
    warmSessionVersion();
  }

  @Test
  @DisplayName("Reservas concurrentes en venta flash")
  void should_reserve_exactly_available_units_when_fifty_http_requests_compete() throws Exception {
    List<HttpResponse<String>> responses = concurrentReservations(50);

    assertThat(responses).filteredOn(response -> response.statusCode() == 201).hasSize(30);
    assertThat(responses).filteredOn(response -> response.statusCode() == 503).isEmpty();
    assertThat(responses)
        .filteredOn(response -> response.statusCode() == 409)
        .hasSize(20)
        .allMatch(response -> response.body().contains(INSUFFICIENT_STOCK_TYPE));
    assertThat(available()).isZero();
  }

  @Test
  @DisplayName("Stock ocupado")
  void should_return_stock_busy_when_http_reservation_cannot_acquire_lock() throws Exception {
    CountDownLatch lockAcquired = new CountDownLatch(1);
    CountDownLatch releaseLock = new CountDownLatch(1);
    ExecutorService holderExecutor = Executors.newSingleThreadExecutor();
    Future<?> holder = holderExecutor.submit(() -> holdLock(lockAcquired, releaseLock));
    assertThat(lockAcquired.await(10, SECONDS)).isTrue();

    // Antes se medía el tiempo total de la petición HTTP (entre 1,5 y 3,5 s), y fallaba por carga
    // de la máquina en los dos sentidos. Ahora se comprueba lo que importa: PostgreSQL ve la
    // reserva esperando el bloqueo (no falla al instante como un NOWAIT) y responde 503 mientras el
    // bloqueo sigue retenido, así que solo ha podido vencer el lock timeout (no se queda colgada).
    ExecutorService requestExecutor = Executors.newSingleThreadExecutor();
    try {
      Future<HttpResponse<String>> pending = requestExecutor.submit(() -> sendReservation(1));
      AtomicBoolean waitedOnLock = new AtomicBoolean();
      await()
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofMillis(20))
          .until(
              () -> {
                if (lockWaiters() > 0) {
                  waitedOnLock.set(true);
                }
                return waitedOnLock.get() || pending.isDone();
              });
      HttpResponse<String> response = get(pending, 10);

      assertThat(waitedOnLock).as("la reserva esperó el bloqueo de la fila").isTrue();
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.headers().firstValue("Retry-After")).contains("1");
      assertThat(response.body()).contains(STOCK_BUSY_TYPE, "\"title\":\"Stock busy\"");
      assertThat(available()).isEqualTo(30);
    } finally {
      requestExecutor.shutdownNow();
      releaseLock.countDown();
      holder.get(10, SECONDS);
      holderExecutor.shutdownNow();
    }
  }

  private List<HttpResponse<String>> concurrentReservations(int requests) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(requests);
    Callable<HttpResponse<String>> attempt =
        () -> {
          if (!start.await(10, SECONDS)) {
            throw new IllegalStateException("workers did not start");
          }
          return sendReservation(1);
        };
    try {
      List<Future<HttpResponse<String>>> futures =
          java.util.stream.IntStream.range(0, requests)
              .mapToObj(index -> executor.submit(attempt))
              .toList();
      start.countDown();
      return futures.stream().map(future -> get(future, 30)).toList();
    } finally {
      executor.shutdownNow();
    }
  }

  private HttpResponse<String> sendReservation(int units) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    "http://localhost:" + port + "/api/products/" + PRODUCT_ID + "/reservations"))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + bearer)
            .POST(HttpRequest.BodyPublishers.ofString("{\"units\":" + units + "}"))
            .build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static <T> T get(Future<T> future, int timeoutSeconds) {
    try {
      return future.get(timeoutSeconds, SECONDS);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("worker was interrupted", exception);
    } catch (ExecutionException | TimeoutException exception) {
      throw new IllegalStateException("worker did not finish", exception);
    }
  }

  private void holdLock(CountDownLatch lockAcquired, CountDownLatch releaseLock) {
    try (Connection connection = dataSource.getConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "select product_id from stock where product_id = ? for update")) {
      connection.setAutoCommit(false);
      statement.setObject(1, PRODUCT_ID);
      statement.executeQuery().close();
      lockAcquired.countDown();
      if (!releaseLock.await(10, SECONDS)) {
        throw new IllegalStateException("lock release was not requested");
      }
      connection.rollback();
    } catch (SQLException | InterruptedException exception) {
      throw new IllegalStateException("could not hold stock lock", exception);
    }
  }

  private int lockWaiters() {
    return jdbcTemplate.queryForObject(
        """
        select count(*) from pg_stat_activity
        where wait_event_type = 'Lock' and datname = current_database()
          and query ilike '%from stock%' and pid <> pg_backend_pid()
        """,
        Integer.class);
  }

  private int available() {
    return jdbcTemplate.queryForObject(
        "select available from stock where product_id = ?", Integer.class, PRODUCT_ID);
  }

  private void warmSessionVersion() {
    try {
      HttpRequest request =
          HttpRequest.newBuilder()
              .uri(URI.create("http://localhost:" + port + "/api/orders?status=PAID"))
              .timeout(Duration.ofSeconds(10))
              .header("Authorization", "Bearer " + bearer)
              .GET()
              .build();
      HttpResponse<String> response =
          HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as("precalentado autenticado").isEqualTo(403);
    } catch (IOException exception) {
      throw new IllegalStateException("cannot warm session version", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("cannot warm session version", exception);
    }
  }
}
