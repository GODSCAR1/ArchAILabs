package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability.CheckoutCompensationLogAdapter;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

class CheckoutTimeoutCompensationIT extends CheckoutTimeoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  private final Logger logger =
      (Logger) LoggerFactory.getLogger(CheckoutCompensationLogAdapter.class);
  private final ListAppender<ILoggingEvent> capture = new ListAppender<>();

  @BeforeEach
  void attach() {
    capture.start();
    logger.addAppender(capture);
  }

  @AfterEach
  void detach() {
    logger.detachAppender(capture);
  }

  @ParameterizedTest
  @EnumSource(CompensationStep.class)
  @DisplayName("Compensación sin respuesta agota tres reintentos y alerta")
  void should_alert_once_when_compensation_retries_are_exhausted(CompensationStep step) {
    UUID sagaId = reachStuck(step);
    String orderId = orderId(sagaId).toString();
    int sends = stepCommands(sagaId, step);

    advanceClockTo(deadlineOrNextDay(sagaId));
    checkoutTimeoutJob.runOnce();

    assertThat(sagaState(sagaId)).isEqualTo("COMPENSATION_STUCK");
    assertThat(stepOf(sagaId)).isEqualTo(step.name());
    assertThat(stepCommands(sagaId, step)).isEqualTo(sends);
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("PENDING");
    assertThat(available(PRODUCT))
        .as("la reserva sigue retenida mientras la compensación no confirma")
        .isEqualTo(step == CompensationStep.REFUND_PAYMENT ? 8 : 10);
    assertThat(capture.list)
        .singleElement()
        .satisfies(event -> assertAlert(event, sagaId, orderId, step));
  }

  @ParameterizedTest
  @EnumSource(CompensationStep.class)
  @DisplayName("Respuesta tardía del paso atascado permite continuar")
  void should_continue_when_stuck_step_reply_arrives(CompensationStep step) {
    UUID sagaId = reachStuck(step);

    if (step == CompensationStep.REFUND_PAYMENT) {
      sendReply(CheckoutKafka.paymentRefunded(sagaId), sagaId);
    } else {
      sendReply(CheckoutKafka.stockReleased(sagaId), sagaId);
    }
    settleCheckout();

    assertThat(sagaState(sagaId)).isEqualTo("FAILED");
    assertThat(orderStatus(orderId(sagaId))).isEqualTo("REJECTED");
    assertThat(events(orderId(sagaId))).containsExactly("order.rejected.v1");
    assertThat(available(PRODUCT)).isEqualTo(10);
  }

  private UUID reachStuck(CompensationStep step) {
    UUID sagaId = step == CompensationStep.REFUND_PAYMENT ? refunding() : releasing();
    for (int attempt = 0; attempt < 4; attempt++) {
      advanceToDeadline(sagaId);
      checkoutTimeoutJob.runOnce();
    }
    assertThat(sagaState(sagaId)).isEqualTo("COMPENSATION_STUCK");
    assertThat(stepOf(sagaId)).isEqualTo(step.name());
    assertThat(retries(sagaId)).isEqualTo(3);
    assertThat(stepCommands(sagaId, step)).isEqualTo(4);
    assertThat(capture.list).hasSize(1);
    return sagaId;
  }

  private UUID refunding() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID sagaId = UUID.randomUUID();
    start(sagaId, order, "25.30");
    settleCheckout();
    advanceToDeadline(sagaId);
    checkoutTimeoutJob.runOnce();
    assertThat(sagaState(sagaId)).isEqualTo("REFUNDING_PAYMENT");
    return sagaId;
  }

  private UUID releasing() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID sagaId = UUID.randomUUID();
    start(sagaId, order, "25.30");
    advanceToDeadline(sagaId);
    checkoutTimeoutJob.runOnce();
    assertThat(sagaState(sagaId)).isEqualTo("RELEASING_STOCK");
    return sagaId;
  }

  private void assertAlert(
      ILoggingEvent event, UUID sagaId, String orderId, CompensationStep step) {
    assertThat(event.getLevel()).isEqualTo(Level.ERROR);
    assertThat(event.getFormattedMessage()).contains(sagaId.toString(), orderId, step.name(), "3");
  }

  private String stepOf(UUID sagaId) {
    return jdbc.queryForObject(
        "select compensation_step from checkout_saga where id = ?", String.class, sagaId);
  }

  private int retries(UUID sagaId) {
    return jdbc.queryForObject(
        "select retries from checkout_saga where id = ?", Integer.class, sagaId);
  }

  private Instant deadlineOrNextDay(UUID sagaId) {
    Timestamp found =
        jdbc.queryForObject(
            "select deadline from checkout_saga where id = ?", Timestamp.class, sagaId);
    return found == null ? Instant.now().plus(Duration.ofDays(1)) : found.toInstant();
  }

  private int stepCommands(UUID sagaId, CompensationStep step) {
    String type = step == CompensationStep.REFUND_PAYMENT ? "RefundPayment" : "ReleaseStock";
    return jdbc.queryForObject(
        """
        select count(*) from checkout_command_outbox
        where saga_id = ? and message->>'type' = ?
        """,
        Integer.class,
        sagaId,
        type);
  }
}
