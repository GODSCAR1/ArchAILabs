package com.codeja.master_acdc.ordering;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Observador monetario del participante real de Pagos: lee su ledger con el rol propietario y
 * comprueba que es dueño del esquema. Vive solo en {@code src/test}.
 */
final class CheckoutPaymentsLedger {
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

  private final JdbcTemplate observer;
  private final String owner;

  CheckoutPaymentsLedger(JdbcTemplate observer, String owner) {
    this.observer = observer;
    this.owner = owner;
  }

  Ledger ledger(List<UUID> sagas) {
    requireOwner();
    List<Movement> movements =
        observer.query(
            """
            select payment_id, operation, coalesce(sum(amount), 0) as amount, count(*) as moves
            from payments.fake_gateway_operation
            where payment_id = any(?) and currency = 'COP'
            group by payment_id, operation
            """,
            statement ->
                statement.setArray(
                    1, statement.getConnection().createArrayOf("uuid", sagas.toArray())),
            (row, index) ->
                new Movement(
                    row.getObject("payment_id", UUID.class),
                    row.getString("operation"),
                    row.getBigDecimal("amount"),
                    row.getLong("moves")));
    return Ledger.of(movements);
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
