package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.Decision;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.RetryKey;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.jspecify.annotations.Nullable;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

/**
 * Conecta {@link KafkaConsumerFailurePolicy} con el {@link DefaultErrorHandler} (docs/events.md).
 *
 * <p>El manejador avisa de cada fallo a {@link #failedDelivery} antes de pedir la siguiente espera,
 * en el mismo hilo: ahí decide la política y la {@link BackOffExecution} devuelve esa decisión
 * ({@code STOP} = conservar en el DLT). Así la categoría se evalúa en cada fallo y el presupuesto
 * de inesperadas no se reinicia al cambiar de excepción. Si el DLT no confirma, el registro no
 * avanza: el siguiente fallo espera como infraestructura (0,5 s, factor 2, máximo 30 s) antes de
 * volver a intentar el DLT, sin bucle ocupado.
 */
public final class KafkaConsumerFailureHandling
    implements RetryListener, ConsumerAwareRebalanceListener, AutoCloseable {

  // Espera de la comprobación inicial del manejador y de un fallo sin decisión registrada: nunca
  // STOP, para que el manejador no se configure sin reintentos.
  private static final long WAIT_WITHOUT_DECISION_MS = 500L;
  private static final long RECOVERY_RETRY_INITIAL_MS = 500L;
  private static final long RECOVERY_RETRY_MAX_MS = 30_000L;
  private static final int RECOVERY_RETRY_MAX_EXPONENT = 6;
  private static final String UNKNOWN_CONSUMER = "unknown";

  private final KafkaConsumerFailurePolicy policy = new KafkaConsumerFailurePolicy();
  private final ThreadLocal<Long> nextWait = new ThreadLocal<>();
  private final Map<PartitionKey, RetryKey> pendingByPartition = new HashMap<>();
  private final Map<RetryKey, Integer> failedRecoveries = new HashMap<>();
  private final Map<RetryKey, Boolean> recoveryWaitDue = new HashMap<>();

  public KafkaConsumerFailureHandling() {}

  /** Manejador de errores con la política común sobre el recoverer del servicio. */
  public DefaultErrorHandler errorHandler(ConsumerRecordRecoverer recoverer) {
    Objects.requireNonNull(recoverer, "recoverer");
    DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff());
    // La política decide para toda excepción (el veneno, con STOP inmediato): el clasificador del
    // manejador no recupera por su cuenta ni se salta el control del DLT fallido.
    handler.setClassifications(Map.of(), true);
    handler.setResetStateOnExceptionChange(false);
    handler.setResetStateOnRecoveryFailure(false);
    handler.setRetryListeners(this);
    return handler;
  }

  @Override
  public void failedDelivery(ConsumerRecord<?, ?> record, Exception failure, int deliveryAttempt) {
    RetryKey key = key(record);
    long wait;
    synchronized (this) {
      forgetPreviousRecordOf(key);
      if (recoveryWaitDue.remove(key) != null) {
        wait = recoveryRetryWait(failedRecoveries.getOrDefault(key, 1));
      } else {
        Decision decision = policy.onFailure(key, failure);
        wait =
            decision instanceof Decision.RetryAfter retry
                ? retry.intervalMs()
                : BackOffExecution.STOP;
      }
    }
    nextWait.set(wait);
  }

  @Override
  public void recovered(ConsumerRecord<?, ?> record, Exception failure) {
    RetryKey key = key(record);
    synchronized (this) {
      release(key);
      pendingByPartition.remove(PartitionKey.of(key), key);
    }
  }

  @Override
  public void recoveryFailed(ConsumerRecord<?, ?> record, Exception original, Exception failure) {
    RetryKey key = key(record);
    synchronized (this) {
      failedRecoveries.merge(key, 1, Integer::sum);
      recoveryWaitDue.put(key, Boolean.TRUE);
    }
  }

  @Override
  public void onPartitionsRevokedBeforeCommit(
      Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    forgetConsumer(consumer.groupMetadata().groupId());
  }

  @Override
  public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    forgetConsumer(consumer.groupMetadata().groupId());
  }

  @Override
  public void close() {
    synchronized (this) {
      policy.forgetAll();
      pendingByPartition.clear();
      failedRecoveries.clear();
      recoveryWaitDue.clear();
      nextWait.remove();
    }
  }

  /** Si un registro conserva seguimiento en memoria. Lectura para las pruebas del ciclo de vida. */
  boolean isTracking(RetryKey key) {
    synchronized (this) {
      return key.equals(pendingByPartition.get(PartitionKey.of(key)))
          || failedRecoveries.containsKey(key)
          || recoveryWaitDue.containsKey(key)
          || policy.isTracking(key);
    }
  }

  /**
   * Si algún registro conserva seguimiento en memoria. Lectura para las pruebas del ciclo de vida.
   */
  boolean hasTracking() {
    synchronized (this) {
      return !pendingByPartition.isEmpty()
          || !failedRecoveries.isEmpty()
          || !recoveryWaitDue.isEmpty()
          || policy.hasTracking();
    }
  }

  private void forgetConsumer(String consumer) {
    synchronized (this) {
      policy.forgetConsumer(consumer);
      pendingByPartition.keySet().removeIf(key -> key.consumer().equals(consumer));
      failedRecoveries.keySet().removeIf(key -> key.consumer().equals(consumer));
      recoveryWaitDue.keySet().removeIf(key -> key.consumer().equals(consumer));
    }
  }

  private BackOff backOff() {
    return () -> this::takeNextWait;
  }

  long takeNextWait() {
    @Nullable Long wait = nextWait.get();
    nextWait.remove();
    return wait == null ? WAIT_WITHOUT_DECISION_MS : wait;
  }

  // Un fallo de otro offset en la misma partición indica que el anterior ya terminó: se libera su
  // estado para que solo queden registros pendientes.
  private void forgetPreviousRecordOf(RetryKey key) {
    @Nullable RetryKey previous = pendingByPartition.put(PartitionKey.of(key), key);
    if (previous != null && !previous.equals(key)) {
      release(previous);
    }
  }

  private void release(RetryKey key) {
    policy.forget(key);
    failedRecoveries.remove(key);
    recoveryWaitDue.remove(key);
  }

  private static long recoveryRetryWait(int failures) {
    int exponent = Math.min(Math.max(failures - 1, 0), RECOVERY_RETRY_MAX_EXPONENT);
    return Math.min(RECOVERY_RETRY_INITIAL_MS << exponent, RECOVERY_RETRY_MAX_MS);
  }

  private static RetryKey key(ConsumerRecord<?, ?> record) {
    @Nullable String group = KafkaUtils.getConsumerGroupId();
    return new RetryKey(
        group == null ? UNKNOWN_CONSUMER : group,
        record.topic(),
        record.partition(),
        record.offset());
  }

  private record PartitionKey(String consumer, String topic, int partition) {
    static PartitionKey of(RetryKey key) {
      return new PartitionKey(key.consumer(), key.topic(), key.partition());
    }
  }
}
