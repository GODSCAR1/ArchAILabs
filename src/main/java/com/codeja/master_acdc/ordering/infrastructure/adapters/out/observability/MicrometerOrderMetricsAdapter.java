package com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability;

import com.codeja.master_acdc.ordering.application.PaymentMethod;
import com.codeja.master_acdc.ordering.application.port.OrderMetrics;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Telemetría de negocio del checkout. Difiere contadores y muestras hasta el commit: un rollback no
 * publica nada. Fuera de transacción registra directamente.
 */
public final class MicrometerOrderMetricsAdapter implements OrderMetrics {
  static final String PAID = "shop.orders.paid";
  static final String REJECTED = "shop.payments.rejected";
  static final String DURATION = "shop.checkout.duration";
  static final String OUTBOX_PENDING = "shop.outbox.pending";
  private static final String METHOD = "method";
  private static final String REASON = "reason";
  private static final Set<CheckoutFailureReason> PAYMENT_REASONS =
      Set.of(
          CheckoutFailureReason.PAYMENT_DECLINED,
          CheckoutFailureReason.PAYMENT_TIMEOUT,
          CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE,
          CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED);

  private final Map<PaymentMethod, Counter> paid;
  private final Map<CheckoutFailureReason, Counter> rejected;
  private final Map<PaymentMethod, Timer> finished;
  private final LongSupplier pendingOutbox;

  public MicrometerOrderMetricsAdapter(MeterRegistry registry, LongSupplier pendingOutbox) {
    this.paid = counters(registry, PAID);
    this.rejected = rejectedCounters(registry);
    this.finished = timers(registry);
    this.pendingOutbox = pendingOutbox;
    Gauge.builder(OUTBOX_PENDING, this, MicrometerOrderMetricsAdapter::pending).register(registry);
  }

  /** El gauge observa este adaptador (bean singleton) y este conserva fuerte la fuente. */
  private double pending() {
    return pendingOutbox.getAsLong();
  }

  @Override
  public void paid(PaymentMethod method) {
    afterCommit(() -> paid.get(method).increment());
  }

  @Override
  public void paymentRejected(PaymentMethod method, CheckoutFailureReason reason) {
    Counter counter = rejected.get(reason);
    if (counter == null) {
      throw new IllegalArgumentException("not a payment failure reason: " + reason);
    }
    afterCommit(counter::increment);
  }

  @Override
  public void checkoutFinished(PaymentMethod method, Duration duration) {
    afterCommit(() -> finished.get(method).record(duration));
  }

  private static Map<PaymentMethod, Counter> counters(MeterRegistry registry, String name) {
    return Arrays.stream(PaymentMethod.values())
        .collect(
            Collectors.toUnmodifiableMap(
                method -> method,
                method -> Counter.builder(name).tag(METHOD, method.label()).register(registry)));
  }

  private static Map<CheckoutFailureReason, Counter> rejectedCounters(MeterRegistry registry) {
    return PAYMENT_REASONS.stream()
        .collect(
            Collectors.toUnmodifiableMap(
                reason -> reason,
                reason ->
                    Counter.builder(REJECTED)
                        .tag(METHOD, PaymentMethod.CARD.label())
                        .tag(REASON, reason.name())
                        .register(registry)));
  }

  private static Map<PaymentMethod, Timer> timers(MeterRegistry registry) {
    return Arrays.stream(PaymentMethod.values())
        .collect(
            Collectors.toUnmodifiableMap(
                method -> method,
                method ->
                    Timer.builder(DURATION)
                        .tag(METHOD, method.label())
                        .publishPercentileHistogram()
                        .register(registry)));
  }

  private static void afterCommit(Runnable observation) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      observation.run();
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            observation.run();
          }
        });
  }
}
