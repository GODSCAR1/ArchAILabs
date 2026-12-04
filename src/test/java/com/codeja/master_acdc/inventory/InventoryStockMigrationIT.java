package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockRepositoryAdapter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

class InventoryStockMigrationIT extends IntegrationTest {
  private static final String DATABASE = "inventory_stock_migration";
  private static final String CHECKS = "db/checks/";

  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate admin;
  @Autowired private StockRepositoryAdapter adapter;
  @Autowired private PlatformTransactionManager transactions;
  private JdbcTemplate jdbc;
  private boolean databaseCreated;

  @BeforeEach
  void create_database() {
    admin.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
    admin.execute("CREATE DATABASE " + DATABASE);
    databaseCreated = true;
    jdbc = new JdbcTemplate(dataSource());
  }

  @AfterEach
  void drop_database() {
    if (databaseCreated) {
      admin.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
    }
  }

  @Test
  @DisplayName("Carga inicial incluye todos los saldos existentes")
  void should_enqueue_every_existing_balance_when_migrating_to_publication_version()
      throws Exception {
    migrate("15");
    UUID zero = UUID.randomUUID();
    UUID positive = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, 0)", zero);
    jdbc.update("insert into stock (product_id, available) values (?, 7)", positive);

    migrate("16");

    assertThat(stockVersion(zero)).isEqualTo(1);
    assertThat(stockVersion(positive)).isEqualTo(1);
    assertThat(outbox(zero)).isNotNull();
    assertThat(outbox(positive)).isNotNull();
    assertThat(outbox(zero).get("published_at")).isNull();
    assertThat(outbox(positive).get("published_at")).isNull();
    assertThat(message(zero).path("payload").path("available").asInt()).isZero();
    assertThat(message(positive).path("payload").path("available").asInt()).isEqualTo(7);
    assertThat(message(zero).path("stockVersion").asLong()).isEqualTo(1);
    assertChecksPass();
  }

  @Test
  @DisplayName("Primer saldo de un producto nuevo")
  void should_register_first_event_when_new_product_is_created_after_migration() {
    UUID product = UUID.randomUUID();

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> adapter.save(new StockBalance(product, 0)));

    assertThat(
            admin.queryForObject(
                "select stock_version from stock where product_id = ?", Long.class, product))
        .isEqualTo(1);
    var message = message(admin, product);
    assertThat(message.path("payload").path("available").asInt()).isZero();
    assertThat(message.path("stockVersion").asLong()).isEqualTo(1);
  }

  @Test
  void should_create_empty_outbox_when_database_has_no_stock() throws Exception {
    migrate("15");

    migrate("16");

    assertThat(jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class))
        .isZero();
    assertChecksPass();
  }

  @Test
  void should_rollback_migration_when_outbox_table_already_exists() {
    migrate("15");
    jdbc.update("insert into stock (product_id, available) values (?, 3)", UUID.randomUUID());
    jdbc.execute("create table inventory_stock_outbox (product_id int)");

    assertThatThrownBy(() -> migrate("16")).isInstanceOf(RuntimeException.class);

    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from information_schema.columns
                where table_name = 'stock' and column_name = 'stock_version'
                """,
                Integer.class))
        .isZero();
  }

  private void migrate(String target) {
    Flyway.configure()
        .dataSource(jdbc.getDataSource())
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion(target))
        .load()
        .migrate();
  }

  private Map<String, Object> outbox(UUID productId) {
    List<Map<String, Object>> rows =
        jdbc.queryForList("select * from inventory_stock_outbox where product_id = ?", productId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private tools.jackson.databind.JsonNode message(UUID productId) {
    return message(jdbc, productId);
  }

  private tools.jackson.databind.JsonNode message(JdbcTemplate source, UUID productId) {
    String message =
        source.queryForObject(
            """
            select message::text from inventory_stock_outbox where product_id = ?
            """,
            String.class,
            productId);
    return tools.jackson.databind.json.JsonMapper.builder().build().readTree(message);
  }

  private long stockVersion(UUID productId) {
    return jdbc.queryForObject(
        "select stock_version from stock where product_id = ?", Long.class, productId);
  }

  private void assertChecksPass() throws Exception {
    for (String check :
        List.of("inventory_stock_version_positive", "inventory_stock_outbox_consistent")) {
      String sql =
          new ClassPathResource(CHECKS + check + ".sql").getContentAsString(StandardCharsets.UTF_8);
      assertThat(jdbc.queryForList(sql)).as(check).isEmpty();
    }
  }

  private DataSource dataSource() {
    DriverManagerDataSource source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(
        "jdbc:postgresql://"
            + postgres.getHost()
            + ":"
            + postgres.getMappedPort(5432)
            + "/"
            + DATABASE);
    source.setUsername(postgres.getUsername());
    source.setPassword(postgres.getPassword());
    return source;
  }
}
