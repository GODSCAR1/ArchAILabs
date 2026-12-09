package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutFailurePolicy.Decision;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutFailurePolicy.RetryKey;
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
 * Conecta la política local de Inventario con el {@link DefaultErrorHandler}. El manejador avisa de
 * cada fallo antes de pedir la siguiente espera, en el mismo hilo: ahí decide la política y la
 * {@link BackOffExecution} devuelve esa decisión ({@code STOP} = conservar en el DLT). Así el
 * presupuesto de inesperadas no se reinicia al cambiar de excepción.
 */
public final class InventoryCheckoutFailureHandling
    implements RetryListener, ConsumerAwareRebalanceListener, AutoCloseable {

  private static final long WAIT_WITHOUT_DECISION_MS = 500L;
  private static final long RECOVERY_RETRY_INITIAL_MS = 500L;
  private static final long RECOVERY_RETRY_MAX_MS = 30_000L;
  private static final int RECOVERY_RETRY_MAX_EXPONENT = 6;
  private static final String UNKNOWN_CONSUMER = "unknown";

  private final InventoryCheckoutFailurePolicy policy = new InventoryCheckoutFailurePolicy();
  private final ThreadLocal<Long> nextWait = new ThreadLocal<>();
  private final Map<PartitionKey, RetryKey> pendingByPartition = new HashMap<>();
  private final Map<RetryKey, Integer> failedRecoveries = new HashMap<>();
  private final Map<RetryKey, Boolean> recoveryWaitDue = new HashMap<>();

  public InventoryCheckoutFailureHandling() {}

  /** Manejador de errores con la política común sobre el recoverer del participante. */
  public DefaultErrorHandler errorHandler(ConsumerRecordRecoverer recoverer) {
    Objects.requireNonNull(recoverer, "recoverer");
    DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff());
    handler.setClassifications(Map.of(), true);
    handler.setResetStateOnExceptionChange(false);
    handler.setResetStateOnRecoveryFailure(false);
    handler.setRetryListeners(this);
    return handler;
  }

  @Override
  public void onPartitionsRevokedAfterCommit(
      Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    forgetGroup();
  }

  @Override
  public void onPartitionsLost(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
    forgetGroup();
  }

  @Override
  public void close() {
    synchronized (this) {
      policy.forgetAll();
      pendingByPartition.clear();
      failedRecoveries.clear();
      recoveryWaitDue.clear();
    }
  }

  /** Fallos de recuperación acumulados de un registro: evidencia observable del recoverer. */
  public int recoveryFailures(String consumer, String topic, int partition, long offset) {
    synchronized (this) {
      return failedRecoveries.getOrDefault(
          new InventoryCheckoutFailurePolicy.RetryKey(consumer, topic, partition, offset), 0);
    }
  }

  private void forgetGroup() {
    @Nullable String group = KafkaUtils.getConsumerGroupId();
    forgetConsumer(group == null ? UNKNOWN_CONSUMER : group);
  }

  private void forgetConsumer(String consumer) {
    synchronized (this) {
      policy.forgetConsumer(consumer);
      pendingByPartition.keySet().removeIf(key -> key.consumer().equals(consumer));
      failedRecoveries.keySet().removeIf(key -> key.consumer().equals(consumer));
      recoveryWaitDue.keySet().removeIf(key -> key.consumer().equals(consumer));
    }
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

  BackOff backOff() {
    return () -> this::takeNextWait;
  }

  private long takeNextWait() {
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
