package com.codeja.master_acdc.ordering;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Observador monetario del participante real de Pagos: el estado lo lee con el rol propietario
 * (comprobando que es dueño del esquema) y el dinero, del journal de la pasarela externa simulada
 * (lab S25, ADR 0023). Vive solo en {@code src/test}.
 *
 * <p>Regla del oráculo: como mucho un cargo por clave {@code capture-{sagaId}} y una devolución por
 * {@code refund-{sagaId}}, como haría una pasarela real con Idempotency-Key. Hay cargo si la
 * captura respondió 200 o si la pasarela cobró sin responder (fault, importe 40.00). Un 400
 * (rechazo), un 503 (no procesada) o una petición sin stub no mueven dinero.
 */
final class CheckoutPaymentsLedger {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CAPTURE_PREFIX = "capture-";
  private static final String REFUND_PREFIX = "refund-";

  record Money(BigDecimal amount, long count) {
    static final Money NONE = new Money(new BigDecimal("0.00"), 0);
  }

  record Ledger(Map<UUID, Money> captures, Map<UUID, Money> refunds) {
    static Ledger of(List<Movement> movements) {
      Map<UUID, Money> captures = new HashMap<>();
      Map<UUID, Money> refunds = new HashMap<>();
      for (Movement movement : movements) {
        Money money = new Money(movement.amount(), movement.count());
        if ("CAPTURE".equals(movement.operation())) {
          captures.put(movement.saga(), money);
        }
        if ("REFUND".equals(movement.operation())) {
          refunds.put(movement.saga(), money);
        }
      }
      return new Ledger(Map.copyOf(captures), Map.copyOf(refunds));
    }

    Money captured(UUID saga) {
      return captures.getOrDefault(saga, Money.NONE);
    }

    Money refunded(UUID saga) {
      return refunds.getOrDefault(saga, Money.NONE);
    }

    BigDecimal net(UUID saga) {
      return captured(saga).amount().subtract(refunded(saga).amount());
    }

    BigDecimal capturedTotal(List<UUID> sagas) {
      return total(captures, sagas);
    }

    BigDecimal refundedTotal(List<UUID> sagas) {
      return total(refunds, sagas);
    }

    long capturedCount(List<UUID> sagas) {
      return count(captures, sagas);
    }

    long refundedCount(List<UUID> sagas) {
      return count(refunds, sagas);
    }

    private static BigDecimal total(Map<UUID, Money> movements, List<UUID> sagas) {
      BigDecimal total = BigDecimal.ZERO;
      for (UUID saga : sagas) {
        total = total.add(movements.getOrDefault(saga, Money.NONE).amount());
      }
      return total;
    }

    private static long count(Map<UUID, Money> movements, List<UUID> sagas) {
      long total = 0;
      for (UUID saga : sagas) {
        total += movements.getOrDefault(saga, Money.NONE).count();
      }
      return total;
    }
  }

  private record Movement(UUID saga, String operation, BigDecimal amount, long count) {}

  private record Operation(UUID saga, String operation) {
    Movement withAmount(BigDecimal amount) {
      return new Movement(saga, operation, amount, 1);
    }
  }

  private final JdbcTemplate observer;
  private final String owner;
  private final WireMock gateway;

  CheckoutPaymentsLedger(JdbcTemplate observer, String owner, WireMock gateway) {
    this.observer = observer;
    this.owner = owner;
    this.gateway = gateway;
  }

  Ledger ledger(List<UUID> sagas) {
    requireOwner();
    Set<UUID> wanted = Set.copyOf(sagas);
    Map<String, Movement> movements = new LinkedHashMap<>();
    for (ServeEvent event : gateway.getServeEvents()) {
      // Idempotencia de la pasarela: la clave repetida no es un segundo movimiento.
      Optional<Movement> move = movement(event, wanted);
      move.ifPresent(found -> movements.putIfAbsent(idempotencyKey(event), found));
    }
    return Ledger.of(List.copyOf(movements.values()));
  }

  private static Optional<Movement> movement(ServeEvent event, Set<UUID> wanted) {
    if (!isMovingPost(event)) {
      return Optional.empty();
    }
    return operation(idempotencyKey(event))
        .filter(operation -> wanted.contains(operation.saga()))
        .flatMap(operation -> amountInCop(event).map(operation::withAmount));
  }

  private static boolean isMovingPost(ServeEvent event) {
    return event.getWasMatched()
        && "POST".equals(event.getRequest().getMethod().value())
        && idempotencyKey(event) != null
        && movedMoney(event);
  }

  private static String idempotencyKey(ServeEvent event) {
    return event.getRequest().getHeader("Idempotency-Key");
  }

  private static Optional<Operation> operation(String key) {
    if (key.startsWith(CAPTURE_PREFIX)) {
      return Optional.of(new Operation(saga(key, CAPTURE_PREFIX), "CAPTURE"));
    }
    if (key.startsWith(REFUND_PREFIX)) {
      return Optional.of(new Operation(saga(key, REFUND_PREFIX), "REFUND"));
    }
    return Optional.empty();
  }

  private static UUID saga(String key, String prefix) {
    return UUID.fromString(key.substring(prefix.length()));
  }

  private static Optional<BigDecimal> amountInCop(ServeEvent event) {
    JsonNode body = JSON.readTree(event.getRequest().getBodyAsString());
    if (!"COP".equals(body.path("currency").asText(""))) {
      return Optional.empty();
    }
    return Optional.of(new BigDecimal(body.path("amount").asText()));
  }

  private static boolean movedMoney(ServeEvent event) {
    return event.getResponse().getStatus() == 200 || event.getResponse().getFault() != null;
  }

  String paymentStatus(UUID saga) {
    List<String> statuses =
        observer.queryForList(
            "select status from payments.checkout_payment where id = ?", String.class, saga);
    return statuses.isEmpty() ? null : statuses.getFirst();
  }

  boolean hasPayment(UUID saga) {
    return count("select count(*) from payments.checkout_payment where id = ?", saga) > 0;
  }

  boolean hasTable(String table) {
    return count(
            """
            select count(*) from information_schema.tables
            where table_schema = 'payments' and table_name = ?
            """,
            table)
        > 0;
  }

  long appliedMigrations() {
    return count("select count(*) from payments.flyway_schema_history");
  }

  long pendingReplies() {
    return count("select count(*) from payments.checkout_reply_outbox where published_at is null");
  }

  private void requireOwner() {
    String user = observer.queryForObject("select current_user", String.class);
    Long owned =
        observer.queryForObject(
            """
            select count(*) from pg_namespace
            where nspname = 'payments' and pg_get_userbyid(nspowner) = current_user
            """,
            Long.class);
    if (!owner.equals(user) || owned == null || owned != 1L) {
      throw new IllegalStateException("El observador no es el propietario del esquema payments");
    }
  }

  private long count(String sql, Object... arguments) {
    Long value = observer.queryForObject(sql, Long.class, arguments);
    return value == null ? 0 : value;
  }
}
