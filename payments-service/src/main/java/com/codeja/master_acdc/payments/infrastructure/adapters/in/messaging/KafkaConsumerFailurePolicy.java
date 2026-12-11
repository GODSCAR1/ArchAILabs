package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayInfrastructureException;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.support.converter.ConversionException;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.invocation.MethodArgumentResolutionException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Política técnica de los consumidores de Pagos (docs/events.md): veneno &gt; infraestructura &gt;
 * inesperada sobre toda la cadena causal, y presupuesto acumulado por consumidor/topic/partición/
 * offset. No conoce los listeners ni Spring: la configuración la conecta al manejador y al DLT.
 */
final class KafkaConsumerFailurePolicy {

  private static final long[] UNEXPECTED_WAITS_MS = {100L, 200L, 400L};
  private static final long INFRASTRUCTURE_INITIAL_MS = 500L;
  private static final long INFRASTRUCTURE_MAX_MS = 30_000L;
  private static final int INFRASTRUCTURE_MAX_EXPONENT = 6;
  private static final Set<String> MONGO_INFRASTRUCTURE =
      Set.of("com.mongodb.MongoSocketException", "com.mongodb.MongoTimeoutException");

  private final Map<RetryKey, RetryState> retries = new HashMap<>();

  /** Identidad del presupuesto: grupo/consumidor + topic + partición + offset. */
  public record RetryKey(String consumer, String topic, int partition, long offset) {
    public RetryKey {
      Objects.requireNonNull(consumer, "consumer");
      Objects.requireNonNull(topic, "topic");
    }
  }

  /** Resultado del fallo: esperar un reintento o enviar al DLT. */
  public sealed interface Decision {

    /** Reintentar tras la espera indicada, en milisegundos. */
    record RetryAfter(long intervalMs) implements Decision {}

    /** Presupuesto agotado o veneno: conservar el registro en el DLT antes de continuar. */
    record Recover() implements Decision {}
  }

  /** Categoría de un fallo, aplicada a toda su cadena causal. */
  public enum Category {
    POISON,
    INFRASTRUCTURE,
    UNEXPECTED
  }

  /**
   * Clasifica un fallo recorriendo toda la cadena de causas. Un veneno prevalece sobre
   * infraestructura y esta sobre una inesperada.
   */
  public static Category classify(Throwable failure) {
    Objects.requireNonNull(failure, "failure");
    Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    boolean infrastructure = false;
    Throwable cause = failure;
    while (cause != null && visited.add(cause)) {
      if (isPoison(cause)) {
        return Category.POISON;
      }
      infrastructure = infrastructure || isInfrastructure(cause);
      cause = cause.getCause();
    }
    return infrastructure ? Category.INFRASTRUCTURE : Category.UNEXPECTED;
  }

  /**
   * Decide la siguiente acción para un fallo del registro. Ignora el fallo tras un DLT fallido: con
   * el presupuesto agotado devuelve {@link Decision.Recover} hasta que se libere la clave.
   */
  public Decision onFailure(RetryKey key, Throwable failure) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(failure, "failure");
    Category category = classify(failure);
    if (category == Category.POISON) {
      return new Decision.Recover();
    }
    RetryState state = retries.computeIfAbsent(key, ignored -> new RetryState());
    return switch (category) {
      case INFRASTRUCTURE -> new Decision.RetryAfter(state.nextInfrastructureWait());
      case UNEXPECTED -> state.nextUnexpected();
      case POISON -> new Decision.Recover();
    };
  }

  /** Libera el estado de un registro completado o ya conservado en el DLT. */
  public void forget(RetryKey key) {
    retries.remove(key);
  }

  /** Libera el estado de un consumidor al dejar de poseer su asignación o su hilo. */
  public void forgetConsumer(String consumer) {
    retries.keySet().removeIf(key -> key.consumer().equals(consumer));
  }

  /** Libera todo el estado del consumidor cerrado. */
  public void forgetAll() {
    retries.clear();
  }

  /**
   * Si el presupuesto de un registro sigue retenido. Lectura para las pruebas del ciclo de vida.
   */
  boolean isTracking(RetryKey key) {
    return retries.containsKey(key);
  }

  /** Si algún presupuesto sigue retenido. Lectura para las pruebas del ciclo de vida. */
  boolean hasTracking() {
    return !retries.isEmpty();
  }

  private static boolean isPoison(Throwable failure) {
    return failure instanceof DeserializationException
        || failure instanceof MessageConversionException
        || failure instanceof ConversionException
        || failure instanceof MethodArgumentResolutionException
        || failure instanceof NoSuchMethodException
        || failure instanceof ClassCastException
        || failure instanceof PaymentCheckoutCommandRejectedException;
  }

  private static boolean isInfrastructure(Throwable failure) {
    return failure instanceof TransientDataAccessException
        || failure instanceof RecoverableDataAccessException
        || failure instanceof DataAccessResourceFailureException
        || failure instanceof CannotCreateTransactionException
        || failure instanceof PaymentGatewayInfrastructureException
        || hasMongoFamilyName(failure)
        || failure instanceof RetriableException;
  }

  // Pagos no depende del driver de Mongo: reconoce sus dos familias por el nombre cualificado
  // exacto de la clase o de un ancestro, sin Class.forName ni MongoException genérica.
  private static boolean hasMongoFamilyName(Throwable failure) {
    for (Class<?> type = failure.getClass(); type != null; type = type.getSuperclass()) {
      if (MONGO_INFRASTRUCTURE.contains(type.getName())) {
        return true;
      }
    }
    return false;
  }

  private static final class RetryState {
    private int unexpectedRetries;
    private int infrastructureRetries;

    long nextInfrastructureWait() {
      int exponent = Math.min(infrastructureRetries, INFRASTRUCTURE_MAX_EXPONENT);
      long wait = INFRASTRUCTURE_INITIAL_MS << exponent;
      infrastructureRetries++;
      return Math.min(wait, INFRASTRUCTURE_MAX_MS);
    }

    Decision nextUnexpected() {
      if (unexpectedRetries < UNEXPECTED_WAITS_MS.length) {
        long wait = UNEXPECTED_WAITS_MS[unexpectedRetries];
        unexpectedRetries++;
        return new Decision.RetryAfter(wait);
      }
      return new Decision.Recover();
    }
  }
}
