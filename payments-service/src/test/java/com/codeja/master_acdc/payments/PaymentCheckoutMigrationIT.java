package com.codeja.master_acdc.payments;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class PaymentCheckoutMigrationIT extends IntegrationTest {
  private static final String DATABASE = "checkout_migration";
  private static final List<String> CHECKS =
      List.of(
          "checkout_payment_invalid_amount.sql",
          "fake_gateway_duplicate_movement.sql",
          "refunded_payment_non_zero_net.sql",
          "checkout_dangling_reference.sql");

  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("La migración V2 conserva las autorizaciones y sus restricciones")
  void should_keep_authorizations_and_constraints_when_v2_is_migrated() throws Exception {
    String url = isolatedDatabase();
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword());
    flyway(dataSource, MigrationVersion.fromVersion("1")).migrate();
    JdbcTemplate migration = new JdbcTemplate(dataSource);
    UUID authorization = insertAuthorization(migration);

    flyway(dataSource, MigrationVersion.LATEST).migrate();

    assertAuthorizationIsKept(migration, authorization);
    assertCheckoutTablesExist(migration);
    assertConstraintsRejectInvalidRows(migration);
    UUID paymentId = insertPaidAndRefunded(migration);
    assertChecksAreEmpty(migration);
    assertThat(
            migration.queryForObject(
                """
                SELECT count(*) FROM payments.checkout_payment WHERE id = ?
                """,
                Long.class,
                paymentId))
        .isEqualTo(1L);
  }

  private String isolatedDatabase() {
    jdbc.execute(
        """
        DROP DATABASE IF EXISTS checkout_migration WITH (FORCE)
        """);
    jdbc.execute(
        """
        CREATE DATABASE checkout_migration
        """);
    String url = postgres.getJdbcUrl();
    return url.substring(0, url.lastIndexOf('/') + 1) + DATABASE;
  }

  private static Flyway flyway(DriverManagerDataSource dataSource, MigrationVersion target) {
    return Flyway.configure()
        .dataSource(dataSource)
        .schemas("payments")
        .defaultSchema("payments")
        .locations("classpath:db/migration")
        .target(target)
        .load();
  }

  private static UUID insertAuthorization(JdbcTemplate migration) {
    UUID authorization = UUID.randomUUID();
    migration.update(
        """
        INSERT INTO payments.authorizations
          (id, subject, idempotency_key, amount, currency, result)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        authorization,
        "subject",
        "restart-test",
        new BigDecimal("1.00"),
        "COP",
        "AUTHORIZED");
    return authorization;
  }

  private static void assertAuthorizationIsKept(JdbcTemplate migration, UUID authorization) {
    assertThat(
            migration.queryForObject(
                """
                SELECT count(*) FROM payments.authorizations WHERE id = ?
                """,
                Long.class,
                authorization))
        .isEqualTo(1L);
  }

  private static void assertCheckoutTablesExist(JdbcTemplate migration) {
    assertThat(
            migration.queryForObject(
                """
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'payments'
                  AND table_name IN
                    ('checkout_payment', 'fake_gateway_operation', 'checkout_reply_outbox')
                """,
                Long.class))
        .isEqualTo(3L);
  }

  private static void assertConstraintsRejectInvalidRows(JdbcTemplate migration) {
    assertThatThrownBy(() -> insertPayment(migration, new BigDecimal("-0.01"), "EUR"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> insertPayment(migration, null, "EUR"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> insertPayment(migration, new BigDecimal("1.00"), "eur"))
        .isInstanceOf(DataAccessException.class);
  }

  private static void assertChecksAreEmpty(JdbcTemplate migration) throws Exception {
    for (String check : CHECKS) {
      String sql = new ClassPathResource("db/checks/" + check).getContentAsString(UTF_8);
      assertThat(migration.queryForList(sql)).as(check).isEmpty();
    }
  }

  private static void insertPayment(JdbcTemplate migration, BigDecimal total, String currency) {
    Timestamp now = Timestamp.from(Instant.parse("2031-04-01T10:00:00Z"));
    migration.update(
        """
        INSERT INTO payments.checkout_payment
          (id, order_id, total, currency, status, charged, cancelled_before_capture,
           created_at, updated_at)
        VALUES (?, ?, ?, ?, 'PENDING', false, false, ?, ?)
        """,
        UUID.randomUUID(),
        UUID.randomUUID(),
        total,
        currency,
        now,
        now);
  }

  private static UUID insertPaidAndRefunded(JdbcTemplate migration) {
    UUID paymentId = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.parse("2031-04-01T10:00:00Z"));
    migration.update(
        """
        INSERT INTO payments.checkout_payment
          (id, order_id, total, currency, status, charged, cancelled_before_capture,
           created_at, updated_at)
        VALUES (?, ?, ?, ?, 'REFUNDED', true, false, ?, ?)
        """,
        paymentId,
        UUID.randomUUID(),
        new BigDecimal("10.00"),
        "EUR",
        now,
        now);
    migration.update(
        """
        INSERT INTO payments.fake_gateway_operation
          (id, payment_id, idempotency_key, operation, amount, currency, occurred_at)
        VALUES (?, ?, ?, 'CAPTURE', ?, ?, ?), (?, ?, ?, 'REFUND', ?, ?, ?)
        """,
        UUID.randomUUID(),
        paymentId,
        "capture-" + paymentId,
        new BigDecimal("10.00"),
        "EUR",
        now,
        UUID.randomUUID(),
        paymentId,
        "refund-" + paymentId,
        new BigDecimal("10.00"),
        "EUR",
        now);
    return paymentId;
  }
}
