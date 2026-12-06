package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.CheckoutReplyRejectedException;
import com.codeja.master_acdc.ordering.application.CheckoutSagaNotFoundException;
import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.Category;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.Decision;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.RetryKey;
import com.mongodb.MongoSocketOpenException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.ServerAddress;
import java.lang.reflect.Method;
import java.util.UUID;
import org.apache.kafka.common.errors.NotLeaderOrFollowerException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.data.mongodb.UncategorizedMongoDbException;
import org.springframework.kafka.support.converter.ConversionException;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.invocation.MethodArgumentResolutionException;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

class KafkaConsumerFailurePolicyTest {

  private static final String TOPIC = "ordering.order-events";

  private final KafkaConsumerFailurePolicy policy = new KafkaConsumerFailurePolicy();

  @Test
  @DisplayName("Las siete familias de infraestructura se reconocen por toda la cadena causal")
  void should_classify_as_infrastructure_when_cause_is_any_of_the_seven_families() {
    assertThat(classify(new CannotAcquireLockException("lock"))).isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new RecoverableDataAccessException("recoverable")))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new DataAccessResourceFailureException("resource")))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new CannotCreateTransactionException("transaction")))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new MongoSocketOpenException("socket", new ServerAddress())))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new MongoTimeoutException("timeout"))).isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new NotLeaderOrFollowerException("kafka")))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(
            classify(
                new ObjectOptimisticLockingFailureException("CheckoutSaga", UUID.randomUUID())))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(
            classify(
                new RuntimeException(
                    "wrapper",
                    new ObjectOptimisticLockingFailureException("Order", UUID.randomUUID()))))
        .isEqualTo(Category.INFRASTRUCTURE);
  }

  @Test
  @DisplayName("Los duplicados, la integridad y las consultas son inesperadas, no infraestructura")
  void should_classify_as_unexpected_when_data_error_is_not_a_recognised_infrastructure_family() {
    assertThat(classify(new DuplicateKeyException("duplicate"))).isEqualTo(Category.UNEXPECTED);
    assertThat(classify(new DataIntegrityViolationException("integrity")))
        .isEqualTo(Category.UNEXPECTED);
    assertThat(classify(new IncorrectResultSizeDataAccessException(1)))
        .isEqualTo(Category.UNEXPECTED);
    assertThat(classify(new UncategorizedMongoDbException("mongo", null)))
        .isEqualTo(Category.UNEXPECTED);
    assertThat(classify(new IllegalStateException("bug"))).isEqualTo(Category.UNEXPECTED);
    assertThat(classify(new NullPointerException())).isEqualTo(Category.UNEXPECTED);
  }

  @Test
  @DisplayName("Los seis fatales de Kafka y los rechazos de Pedidos son veneno")
  void should_classify_as_poison_when_cause_is_a_kafka_fatal_or_an_ordering_rejection()
      throws NoSuchMethodException {
    assertThat(classify(new DeserializationException("bad", new byte[0], false, null)))
        .isEqualTo(Category.POISON);
    assertThat(classify(new MessageConversionException("conversion"))).isEqualTo(Category.POISON);
    assertThat(classify(new ConversionException("converter", new IllegalStateException())))
        .isEqualTo(Category.POISON);
    assertThat(classify(methodArgumentResolutionFailure())).isEqualTo(Category.POISON);
    assertThat(classify(new NoSuchMethodException())).isEqualTo(Category.POISON);
    assertThat(classify(new ClassCastException())).isEqualTo(Category.POISON);
    assertThat(classify(new OrderProjectionRejectedException("missing-amount")))
        .isEqualTo(Category.POISON);
    assertThat(classify(new CheckoutReplyRejectedException("bad-reply")))
        .isEqualTo(Category.POISON);
    assertThat(classify(new CheckoutSagaNotFoundException(UUID.randomUUID())))
        .isEqualTo(Category.POISON);
    assertThat(classify(new RuntimeException("wrapper", new CheckoutReplyRejectedException("x"))))
        .isEqualTo(Category.POISON);
  }

  @Test
  @DisplayName("Un veneno prevalece sobre infraestructura en una cadena mixta")
  void should_classify_as_poison_when_chain_mixes_poison_and_infrastructure() {
    assertThat(classify(new DataAccessResourceFailureException("infra", new ClassCastException())))
        .isEqualTo(Category.POISON);
    assertThat(
            classify(
                new MessageConversionException(
                    "poison", new DataAccessResourceFailureException("infra"))))
        .isEqualTo(Category.POISON);
    assertThat(
            classify(
                new RuntimeException("wrapper", new OrderProjectionRejectedException("poison"))))
        .isEqualTo(Category.POISON);
  }

  @Test
  @DisplayName("Un envoltorio de aplicación o de Kafka conserva la categoría de su causa")
  void should_classify_wrapped_failure_when_wrapper_hides_the_cause() {
    assertThat(
            classify(new RuntimeException("wrapper", new DataAccessResourceFailureException("x"))))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new DataAccessResourceFailureException("x", new IllegalStateException())))
        .isEqualTo(Category.INFRASTRUCTURE);
    assertThat(classify(new RuntimeException("wrapper", new IllegalStateException("bug"))))
        .isEqualTo(Category.UNEXPECTED);
  }

  @Test
  @DisplayName("Una cadena causal cíclica no bloquea la clasificación")
  void should_classify_once_when_causal_chain_has_a_cycle() {
    RuntimeException first = new RuntimeException("first");
    RuntimeException second = new RuntimeException("second", first);
    first.initCause(second);

    assertThat(classify(first)).isEqualTo(Category.UNEXPECTED);

    DataAccessResourceFailureException infrastructure =
        new DataAccessResourceFailureException("infra");
    RuntimeException wrapper = new RuntimeException("wrapper", infrastructure);
    infrastructure.initCause(wrapper);

    assertThat(classify(infrastructure)).isEqualTo(Category.INFRASTRUCTURE);
  }

  @Test
  @DisplayName("Una inesperada concede 100, 200 y 400 ms y la cuarta agota el presupuesto")
  void should_recover_when_fourth_unexpected_failure_occurs() {
    RetryKey key = key("order-summary-projector", 0, 10L);

    assertThat(policy.onFailure(key, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(key, new NullPointerException()))
        .isEqualTo(new Decision.RetryAfter(200L));
    assertThat(policy.onFailure(key, new IllegalArgumentException("third")))
        .isEqualTo(new Decision.RetryAfter(400L));
    assertThat(policy.onFailure(key, new IllegalStateException("fourth")))
        .isEqualTo(new Decision.Recover());
  }

  @Test
  @DisplayName("El presupuesto de inesperadas no se reinicia al cambiar el tipo de fallo")
  void should_keep_unexpected_budget_when_failure_type_changes() {
    RetryKey key = key("order-detail-projector", 1, 20L);

    policy.onFailure(key, new IllegalStateException("first"));
    policy.onFailure(key, new IllegalArgumentException("second"));
    policy.onFailure(key, new NullPointerException());
    assertThat(policy.onFailure(key, new UnsupportedOperationException("fourth")))
        .isEqualTo(new Decision.Recover());
  }

  @Test
  @DisplayName("La infraestructura intercalada conserva el presupuesto de inesperadas")
  void should_keep_unexpected_budget_when_infrastructure_interleaves() {
    RetryKey key = key("daily-sales-projector", 2, 30L);

    assertThat(policy.onFailure(key, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(key, new NullPointerException()))
        .isEqualTo(new Decision.RetryAfter(200L));
    for (int attempt = 0; attempt < 5; attempt++) {
      assertThat(policy.onFailure(key, new DataAccessResourceFailureException("infra")))
          .isInstanceOf(Decision.RetryAfter.class);
    }
    assertThat(policy.onFailure(key, new IllegalStateException("third")))
        .isEqualTo(new Decision.RetryAfter(400L));
    assertThat(policy.onFailure(key, new IllegalStateException("fourth")))
        .isEqualTo(new Decision.Recover());
  }

  @Test
  @DisplayName("La infraestructura espera de forma exponencial hasta 30 s y nunca se agota")
  void should_wait_exponentially_without_exhaustion_when_infrastructure_repeats() {
    RetryKey key = key("order-summary-projector", 0, 40L);
    long[] expected = {500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L};

    for (long wait : expected) {
      assertThat(policy.onFailure(key, new DataAccessResourceFailureException("infra")))
          .isEqualTo(new Decision.RetryAfter(wait));
    }
  }

  @Test
  @DisplayName("La infraestructura no consume el presupuesto de inesperadas")
  void should_not_consume_unexpected_budget_when_infrastructure_fails_first() {
    RetryKey key = key("order-summary-projector", 0, 50L);

    policy.onFailure(key, new DataAccessResourceFailureException("infra"));

    assertThat(policy.onFailure(key, new IllegalStateException("unexpected")))
        .isEqualTo(new Decision.RetryAfter(100L));
  }

  @Test
  @DisplayName("El veneno va al DLT sin espera de procesamiento")
  void should_recover_without_wait_when_failure_is_poison() {
    RetryKey key = key("order-summary-projector", 0, 60L);

    assertThat(policy.onFailure(key, new OrderProjectionRejectedException("bad")))
        .isEqualTo(new Decision.Recover());
    assertThat(policy.onFailure(key, new DeserializationException("bad", new byte[0], false, null)))
        .isEqualTo(new Decision.Recover());
  }

  @Test
  @DisplayName("El presupuesto es independiente por consumidor, topic, partición y offset")
  void should_keep_budgets_independent_when_identity_differs() {
    RetryKey summary = new RetryKey("order-summary-projector", TOPIC, 0, 70L);
    RetryKey detail = new RetryKey("order-detail-projector", TOPIC, 0, 70L);
    RetryKey otherPartition = new RetryKey("order-summary-projector", TOPIC, 1, 70L);
    RetryKey otherTopic = new RetryKey("order-summary-projector", "other.topic", 0, 70L);
    RetryKey otherOffset = new RetryKey("order-summary-projector", TOPIC, 0, 71L);

    assertThat(policy.onFailure(summary, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(detail, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(otherPartition, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(otherTopic, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
    assertThat(policy.onFailure(otherOffset, new IllegalStateException("first")))
        .isEqualTo(new Decision.RetryAfter(100L));
  }

  @Test
  @DisplayName("Los grupos no comparten el presupuesto de un mismo registro")
  void should_keep_three_retries_per_group_when_same_record_fails_under_two_groups() {
    RetryKey summary = new RetryKey("order-summary-projector", TOPIC, 0, 55L);
    RetryKey detail = new RetryKey("order-detail-projector", TOPIC, 0, 55L);

    for (int attempt = 0; attempt < 3; attempt++) {
      long wait = 100L * (1L << attempt);
      assertThat(policy.onFailure(summary, new IllegalStateException("summary")))
          .isEqualTo(new Decision.RetryAfter(wait));
      assertThat(policy.onFailure(detail, new IllegalStateException("detail")))
          .isEqualTo(new Decision.RetryAfter(wait));
    }

    assertThat(policy.onFailure(summary, new IllegalStateException("summary")))
        .isEqualTo(new Decision.Recover());
    assertThat(policy.onFailure(detail, new IllegalStateException("detail")))
        .isEqualTo(new Decision.Recover());
    assertThat(summary.topic()).isEqualTo(detail.topic());
    assertThat(summary.partition()).isEqualTo(detail.partition());
    assertThat(summary.offset()).isEqualTo(detail.offset());
  }

  @Test
  @DisplayName("Olvidar un registro libera su presupuesto")
  void should_start_a_new_budget_when_record_is_forgotten() {
    RetryKey key = key("order-summary-projector", 0, 80L);
    policy.onFailure(key, new IllegalStateException("first"));

    policy.forget(key);

    assertThat(policy.onFailure(key, new IllegalStateException("first again")))
        .isEqualTo(new Decision.RetryAfter(100L));
  }

  @Test
  @DisplayName("Liberar el consumidor descarta los presupuestos de su asignación")
  void should_start_a_new_budget_when_consumer_is_released() {
    RetryKey key = key("order-summary-projector", 0, 90L);
    policy.onFailure(key, new IllegalStateException("first"));

    policy.forgetConsumer("order-summary-projector");

    assertThat(policy.onFailure(key, new IllegalStateException("first again")))
        .isEqualTo(new Decision.RetryAfter(100L));
  }

  @Test
  @DisplayName("Tras agotar el presupuesto, el fallo del DLT no lo reinicia")
  void should_keep_budget_exhausted_when_dlt_delivery_fails() {
    RetryKey key = key("order-summary-projector", 0, 100L);
    policy.onFailure(key, new IllegalStateException("first"));
    policy.onFailure(key, new IllegalStateException("second"));
    policy.onFailure(key, new IllegalStateException("third"));
    policy.onFailure(key, new IllegalStateException("fourth"));

    assertThat(policy.onFailure(key, new DataAccessResourceFailureException("dlt down")))
        .isEqualTo(new Decision.RetryAfter(500L));
    assertThat(policy.onFailure(key, new IllegalStateException("still exhausted")))
        .isEqualTo(new Decision.Recover());
  }

  private static Category classify(Throwable failure) {
    return KafkaConsumerFailurePolicy.classify(failure);
  }

  private static RetryKey key(String consumer, int partition, long offset) {
    return new RetryKey(consumer, TOPIC, partition, offset);
  }

  private static Throwable methodArgumentResolutionFailure() throws NoSuchMethodException {
    Method method = String.class.getDeclaredMethod("indexOf", String.class);
    return new MethodArgumentResolutionException(
        new GenericMessage<>("payload"), new MethodParameter(method, 0));
  }
}
