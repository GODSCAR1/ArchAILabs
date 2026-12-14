package com.codeja.master_acdc;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;

// Lab S26: en los tests Boot no configura métricas ni trazado por defecto. Sin endpoints OTLP
// (solo los pone el compose) no se exporta nada a la red.
@AutoConfigureMetrics
@AutoConfigureTracing
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, IntegrationTestBeans.class})
@ResourceLock("integration-stores")
public abstract class IntegrationTest {
  // Lab S22: el participante de pagos consume los comandos del checkout con su grupo.
  static final String CHECKOUT_COMMANDS_TOPIC = "payments.checkout-commands";
  static final String CHECKOUT_GROUP = "payments-checkout";

  @MockitoSpyBean protected CapturePaymentUseCase spiedCapturePayment;
  @MockitoSpyBean protected RefundPaymentUseCase spiedRefundPayment;
  @MockitoSpyBean protected PublishPaymentEvents spiedPaymentEvents;

  @Autowired private JdbcTemplate jdbc;
  @Autowired private KafkaAdmin kafkaAdmin;

  @Autowired
  @Qualifier("wiremock") private GenericContainer<?> wiremock;

  @BeforeEach
  void cleanStores() {
    // Ningún comando de un test anterior se procesa después de vaciar las tablas.
    awaitCheckoutCommandsConsumed();
    jdbc.execute(
        """
        TRUNCATE TABLE payments.checkout_reply_outbox,
          payments.fake_gateway_operation, payments.checkout_payment,
          payments.authorizations RESTART IDENTITY
        """);
    wiremock().resetToDefaultMappings();
    wiremock().resetRequests();
    wiremock()
        .register(get(urlEqualTo("/.well-known/jwks.json")).willReturn(okJson(TestTokens.jwks())));
  }

  /**
   * Espera a que el grupo del participante haya confirmado todo lo publicado en el topic de
   * comandos (mismo patrón que la raíz); si el topic aún no existe, el lag es cero. No detiene el
   * listener ni mueve offsets.
   */
  protected void awaitCheckoutCommandsConsumed() {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      org.awaitility.Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(100))
          .until(() -> checkoutLag(admin) == 0L);
    }
  }

  private static long checkoutLag(Admin admin) throws Exception {
    if (!admin.listTopics().names().get().contains(CHECKOUT_COMMANDS_TOPIC)) {
      return 0L;
    }
    List<TopicPartition> partitions =
        admin
            .describeTopics(List.of(CHECKOUT_COMMANDS_TOPIC))
            .allTopicNames()
            .get()
            .get(CHECKOUT_COMMANDS_TOPIC)
            .partitions()
            .stream()
            .map(partition -> new TopicPartition(CHECKOUT_COMMANDS_TOPIC, partition.partition()))
            .toList();
    Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
    Map<TopicPartition, OffsetSpec> earliest = new HashMap<>();
    partitions.forEach(
        partition -> {
          latest.put(partition, OffsetSpec.latest());
          earliest.put(partition, OffsetSpec.earliest());
        });
    var ends = admin.listOffsets(latest).all().get();
    var starts = admin.listOffsets(earliest).all().get();
    Map<TopicPartition, OffsetAndMetadata> committed = committedOffsets(admin);
    long lag = 0;
    for (TopicPartition partition : partitions) {
      OffsetAndMetadata position = committed.get(partition);
      long consumed = position == null ? starts.get(partition).offset() : position.offset();
      lag += Math.max(0L, ends.get(partition).offset() - consumed);
    }
    return lag;
  }

  // Un grupo que aún no existe no ha confirmado nada: se cuenta desde el principio y se espera.
  private static Map<TopicPartition, OffsetAndMetadata> committedOffsets(Admin admin)
      throws Exception {
    try {
      return admin.listConsumerGroupOffsets(CHECKOUT_GROUP).partitionsToOffsetAndMetadata().get();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof GroupIdNotFoundException) {
        return Map.of();
      }
      throw failure;
    }
  }

  protected WireMock wiremock() {
    return new WireMock(wiremock.getHost(), wiremock.getMappedPort(8080));
  }
}
