package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import com.codeja.master_acdc.payments.domain.model.PaymentUnavailableReason;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentPersistenceMapperTest {
  private static final UUID SAGA = UUID.fromString("713be12a-bf25-40d8-9297-309c3f670932");
  private static final UUID ORDER = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");

  @Test
  @DisplayName("La fila persistida se reconstruye con el estado y la marca de anulación")
  void should_restore_payment_when_row_contains_every_field() throws Exception {
    try (ResultSet row = mock(ResultSet.class)) {
      when(row.getObject("id", UUID.class)).thenReturn(SAGA);
      when(row.getObject("order_id", UUID.class)).thenReturn(ORDER);
      when(row.getBigDecimal("total")).thenReturn(new BigDecimal("10.00"));
      when(row.getString("currency")).thenReturn("EUR");
      when(row.getString("status")).thenReturn("REFUNDED");
      when(row.getBoolean("cancelled_before_capture")).thenReturn(true);
      when(row.getBoolean("charged")).thenReturn(false);

      Payment payment = PaymentPersistenceMapper.toDomain(row);

      assertThat(payment.id()).isEqualTo(SAGA);
      assertThat(payment.orderId()).isEqualTo(ORDER);
      assertThat(payment.total()).contains(new BigDecimal("10.00"));
      assertThat(payment.currency()).contains("EUR");
      assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
      assertThat(payment.cancelledBeforeCapture()).isTrue();
      assertThat(payment.charged()).isFalse();
    }
  }

  @Test
  @DisplayName("Un pago no disponible se reconstruye con su motivo")
  void should_restore_unavailable_payment_when_reason_is_stored() throws Exception {
    try (ResultSet row = mock(ResultSet.class)) {
      when(row.getObject("id", UUID.class)).thenReturn(SAGA);
      when(row.getObject("order_id", UUID.class)).thenReturn(ORDER);
      when(row.getBigDecimal("total")).thenReturn(new BigDecimal("10.00"));
      when(row.getString("currency")).thenReturn("EUR");
      when(row.getString("status")).thenReturn("UNAVAILABLE");
      when(row.getString("reason")).thenReturn("PAYMENT_CAPACITY_EXCEEDED");

      Payment payment = PaymentPersistenceMapper.toDomain(row);

      assertThat(payment.status()).isEqualTo(PaymentStatus.UNAVAILABLE);
      assertThat(payment.unavailableReason())
          .contains(PaymentUnavailableReason.PAYMENT_CAPACITY_EXCEEDED);
    }
  }

  @Test
  @DisplayName("Una marca sin importe se reconstruye con total y moneda ausentes")
  void should_restore_payment_when_refund_preceded_capture() throws Exception {
    try (ResultSet row = mock(ResultSet.class)) {
      when(row.getObject("id", UUID.class)).thenReturn(SAGA);
      when(row.getObject("order_id", UUID.class)).thenReturn(ORDER);
      when(row.getString("status")).thenReturn("REFUNDED");
      when(row.getBoolean("cancelled_before_capture")).thenReturn(true);
      when(row.getBoolean("charged")).thenReturn(false);

      Payment payment = PaymentPersistenceMapper.toDomain(row);

      assertThat(payment.total()).isEmpty();
      assertThat(payment.currency()).isEmpty();
      assertThat(payment.status()).isEqualTo(PaymentStatus.REFUNDED);
    }
  }
}
