package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class FakePaymentGatewayTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2031-04-01T10:00:00Z"), ZoneOffset.UTC);
  private static final FakePaymentGatewayBehavior BEHAVIOR =
      new FakePaymentGatewayBehavior(
          new BigDecimal("10.00"),
          new BigDecimal("20.00"),
          new BigDecimal("30.00"),
          new BigDecimal("40.00"));

  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final FakePaymentGateway gateway = new FakePaymentGateway(jdbc, BEHAVIOR, CLOCK);

  @Test
  @DisplayName("Una captura aprobada registra su movimiento")
  void should_store_a_movement_when_capture_is_approved() {
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

    assertThat(gateway.capture(SAGA, new BigDecimal("10.00"), "EUR"))
        .isEqualTo(CaptureOutcome.APPROVED);
    verify(jdbc).update(anyString(), any(Object[].class));
  }

  @Test
  @DisplayName("Un cobro sin respuesta registra su movimiento y devuelve silencio")
  void should_store_a_movement_when_capture_is_charged_without_response() {
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

    assertThat(gateway.capture(SAGA, new BigDecimal("40.00"), "EUR"))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
    verify(jdbc).update(anyString(), any(Object[].class));
  }

  @Test
  @DisplayName("Los modos sin movimiento no escriben en la pasarela")
  void should_not_store_when_capture_has_no_movement() {
    assertThat(gateway.capture(SAGA, new BigDecimal("20.00"), "EUR"))
        .isEqualTo(CaptureOutcome.DECLINED);
    assertThat(gateway.capture(SAGA, new BigDecimal("30.00"), "EUR"))
        .isEqualTo(CaptureOutcome.NO_RESPONSE);

    verify(jdbc, never()).update(anyString(), any(Object[].class));
  }

  @Test
  @DisplayName("Una anulación registra su movimiento con la clave derivada")
  void should_store_a_movement_when_refund_is_recorded() {
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

    gateway.refund(SAGA, new BigDecimal("10.00"), "EUR");

    verify(jdbc).update(anyString(), any(Object[].class));
  }

  @Test
  @DisplayName("Una operación equivalente existente se reproduce sin insertar otra")
  void should_accept_a_matching_existing_operation_when_key_conflicts() {
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
    givenExistingOperation("CAPTURE", "10.00", "EUR");

    assertThat(gateway.capture(SAGA, new BigDecimal("10.00"), "EUR"))
        .isEqualTo(CaptureOutcome.APPROVED);
  }

  @Test
  @DisplayName("Una operación con datos incompatibles no se sobrescribe")
  void should_reject_when_existing_operation_differs() {
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
    givenExistingOperation("CAPTURE", "11.00", "EUR");

    assertThatThrownBy(() -> gateway.capture(SAGA, new BigDecimal("10.00"), "EUR"))
        .isInstanceOf(IllegalStateException.class);
  }

  private void givenExistingOperation(String operation, String amount, String currency) {
    doAnswer(
            invocation -> {
              RowMapper<?> mapper = invocation.getArgument(1);
              try (ResultSet row = mock(ResultSet.class)) {
                when(row.getObject("payment_id", UUID.class)).thenReturn(SAGA);
                when(row.getString("operation")).thenReturn(operation);
                when(row.getBigDecimal("amount")).thenReturn(new BigDecimal(amount));
                when(row.getString("currency")).thenReturn(currency);
                return mapper.mapRow(row, 0);
              }
            })
        .when(jdbc)
        .queryForObject(anyString(), any(RowMapper.class), any(Object[].class));
  }
}
