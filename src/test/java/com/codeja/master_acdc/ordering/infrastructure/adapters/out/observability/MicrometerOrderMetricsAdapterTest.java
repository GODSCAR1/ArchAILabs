package com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.codeja.master_acdc.ordering.application.PaymentMethod;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MicrometerOrderMetricsAdapterTest {
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final AtomicLong pending = new AtomicLong(7);
  private final MicrometerOrderMetricsAdapter adapter =
      new MicrometerOrderMetricsAdapter(registry, pending::get);

  @Test
  @DisplayName("Valores de negocio no generan cardinalidad libre")
  void should_keep_exact_names_types_and_tags_when_observing_business_values() {
    adapter.paid(PaymentMethod.CARD);
    adapter.paid(PaymentMethod.CARD);
    for (CheckoutFailureReason reason : paymentReasons()) {
      adapter.paymentRejected(PaymentMethod.CARD, reason);
    }
    adapter.checkoutFinished(PaymentMethod.CARD, Duration.ofMillis(100));
    adapter.checkoutFinished(PaymentMethod.CARD, Duration.ofMillis(100));

    Counter paid = registry.get(MicrometerOrderMetricsAdapter.PAID).counter();
    assertThat(paid).isNotNull();
    assertThat(paid.getId().getTag("method")).isEqualTo("card");
    assertThat(paid.count()).isEqualTo(2.0);

    for (CheckoutFailureReason reason : paymentReasons()) {
      Counter rejected =
          registry
              .get(MicrometerOrderMetricsAdapter.REJECTED)
              .tag("method", "card")
              .tag("reason", reason.name())
              .counter();
      assertThat(rejected).as(reason.name()).isNotNull();
      assertThat(rejected.count()).isEqualTo(1.0);
    }

    Timer timer = registry.get(MicrometerOrderMetricsAdapter.DURATION).timer();
    assertThat(timer).isNotNull();
    assertThat(timer.getId().getTag("method")).isEqualTo("card");
    assertThat(timer.count()).isEqualTo(2);
    assertThat(timer.totalTime(TimeUnit.SECONDS)).isCloseTo(0.2, within(1e-9));

    Gauge gauge = registry.get(MicrometerOrderMetricsAdapter.OUTBOX_PENDING).gauge();
    assertThat(gauge).isNotNull();
    assertThat(gauge.value()).isEqualTo(7.0);
    pending.set(3);
    assertThat(gauge.value()).isEqualTo(3.0);

    assertThat(registry.getMeters()).hasSize(7);
  }

  @ParameterizedTest
  @EnumSource(
      value = CheckoutFailureReason.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {
        "PAYMENT_DECLINED",
        "PAYMENT_TIMEOUT",
        "PAYMENT_GATEWAY_UNAVAILABLE",
        "PAYMENT_CAPACITY_EXCEEDED"
      })
  @DisplayName("Solo los motivos de pago tienen contador de rechazo")
  void should_reject_reason_when_it_is_not_a_payment_failure(CheckoutFailureReason reason) {
    assertThatThrownBy(() -> adapter.paymentRejected(PaymentMethod.CARD, reason))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(
            registry
                .find(MicrometerOrderMetricsAdapter.REJECTED)
                .tag("reason", reason.name())
                .counter())
        .isNull();
  }

  private static CheckoutFailureReason[] paymentReasons() {
    return Stream.of(
            CheckoutFailureReason.PAYMENT_DECLINED,
            CheckoutFailureReason.PAYMENT_TIMEOUT,
            CheckoutFailureReason.PAYMENT_GATEWAY_UNAVAILABLE,
            CheckoutFailureReason.PAYMENT_CAPACITY_EXCEEDED)
        .toArray(CheckoutFailureReason[]::new);
  }
}
