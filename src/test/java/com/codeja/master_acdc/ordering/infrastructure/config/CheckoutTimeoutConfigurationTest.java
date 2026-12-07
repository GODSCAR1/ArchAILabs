package com.codeja.master_acdc.ordering.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.codeja.master_acdc.ordering.application.CheckoutCommandProcessor;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutTimeoutUseCase;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.scheduler.CheckoutTimeoutJob;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

class CheckoutTimeoutConfigurationTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final CheckoutSagaStore STORE = mock(CheckoutSagaStore.class);
  private static final CheckoutCommandProcessor PROCESSOR = mock(CheckoutCommandProcessor.class);
  private static final com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents
      CHECKOUT_EVENTS =
          mock(com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents.class);

  @Test
  @DisplayName("Propiedades de producción configuran la cadencia")
  void should_use_configurable_delays_when_loading_production_properties() {
    Properties properties = load("application.properties");

    assertThat(properties.getProperty("shop.checkout.timeout-job.initial-delay"))
        .isEqualTo("PT10S");
    assertThat(properties.getProperty("shop.checkout.timeout-job.poll-delay")).isEqualTo("PT1S");
  }

  @Test
  @DisplayName("Propiedades de test difieren la pasada automática")
  void should_defer_automatic_execution_when_test_properties_are_loaded() {
    Properties properties = load("application-test.properties");

    assertThat(properties.getProperty("shop.checkout.timeout-job.initial-delay")).isEqualTo("PT1H");
    assertThat(properties.getProperty("shop.checkout.timeout-job.poll-delay")).isEqualTo("PT1H");
  }

  @Test
  @DisplayName("La cadencia no sustituye los cuatro plazos")
  void should_keep_scheduler_properties_separate_when_reading_checkout_deadlines() {
    Properties properties = load("application.properties");

    assertThat(properties.getProperty("shop.checkout.reservation-timeout")).isEqualTo("PT10S");
    assertThat(properties.getProperty("shop.checkout.payment-timeout")).isEqualTo("PT30S");
    assertThat(properties.getProperty("shop.checkout.refund-timeout")).isEqualTo("PT30S");
    assertThat(properties.getProperty("shop.checkout.release-timeout")).isEqualTo("PT10S");
    assertThat(jobProperties(properties))
        .containsExactlyInAnyOrder(
            "shop.checkout.timeout-job.initial-delay", "shop.checkout.timeout-job.poll-delay");
  }

  @Test
  @DisplayName("La pasada usa los placeholders de la cadencia")
  void should_read_scheduler_placeholders_when_inspecting_the_job_annotation() throws Exception {
    Scheduled scheduled =
        CheckoutTimeoutJob.class.getMethod("runOnce").getAnnotation(Scheduled.class);

    assertThat(scheduled.initialDelayString())
        .isEqualTo("${shop.checkout.timeout-job.initial-delay:PT10S}");
    assertThat(scheduled.fixedDelayString())
        .isEqualTo("${shop.checkout.timeout-job.poll-delay:PT1S}");
  }

  @Test
  @DisplayName("Cada vencimiento se confirma en transacción nueva")
  void should_require_new_transaction_when_handling_a_timeout() {
    RecordingTransactionManager manager = new RecordingTransactionManager();
    HandleCheckoutTimeoutUseCase useCase = useCase(manager);

    useCase.handle(SAGA);

    assertThat(manager.started())
        .singleElement()
        .extracting(TransactionDefinition::getPropagationBehavior)
        .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Test
  @DisplayName("La búsqueda de vencidas no abre transacción")
  void should_find_overdue_without_transaction_when_listing_candidates() {
    RecordingTransactionManager manager = new RecordingTransactionManager();
    HandleCheckoutTimeoutUseCase useCase = useCase(manager);

    assertThat(useCase.findOverdue()).isEmpty();
    assertThat(manager.started()).isEmpty();
  }

  @Test
  @DisplayName("El job solo depende del caso de uso")
  void should_delegate_to_the_use_case_when_the_job_runs() {
    CheckoutSagaStore store = mock(CheckoutSagaStore.class);
    HandleCheckoutTimeoutUseCase useCase =
        new CheckoutTimeoutConfiguration()
            .handleCheckoutTimeoutUseCase(
                store,
                PROCESSOR,
                CHECKOUT_EVENTS,
                Clock.systemUTC(),
                new RecordingTransactionManager());
    CheckoutTimeoutJob job = new CheckoutTimeoutConfiguration().checkoutTimeoutJob(useCase);

    job.runOnce();

    org.mockito.Mockito.verify(store)
        .findOverdue(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(50));
  }

  private static HandleCheckoutTimeoutUseCase useCase(PlatformTransactionManager manager) {
    return new CheckoutTimeoutConfiguration()
        .handleCheckoutTimeoutUseCase(
            STORE, PROCESSOR, CHECKOUT_EVENTS, Clock.systemUTC(), manager);
  }

  private static List<String> jobProperties(Properties properties) {
    return properties.stringPropertyNames().stream()
        .filter(name -> name.startsWith("shop.checkout.timeout-job."))
        .toList();
  }

  private static Properties load(String resource) {
    Properties properties = new Properties();
    try (InputStream input =
        CheckoutTimeoutConfigurationTest.class.getClassLoader().getResourceAsStream(resource)) {
      assertThat(input).as(resource).isNotNull();
      properties.load(input);
    } catch (IOException failure) {
      throw new IllegalStateException("could not read " + resource, failure);
    }
    return properties;
  }

  private static final class RecordingTransactionManager
      extends AbstractPlatformTransactionManager {
    private final List<TransactionDefinition> definitions = new ArrayList<>();

    private List<TransactionDefinition> started() {
      return definitions;
    }

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
      definitions.add(definition);
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {}

    @Override
    protected void doRollback(DefaultTransactionStatus status) {}
  }
}
