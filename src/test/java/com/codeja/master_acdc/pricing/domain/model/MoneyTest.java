package com.codeja.master_acdc.pricing.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

  @ParameterizedTest(name = "{0} → {1}")
  @CsvSource({"1.005, 1.00", "1.015, 1.02", "1.025, 1.02", "-1.005, -1.00", "2.0049, 2.00"})
  @DisplayName("Los importes se redondean a 2 decimales con HALF_EVEN (redondeo bancario)")
  void should_round_to_two_decimals_half_even_when_amount_is_created(String raw, String expected) {
    // En el empate (tercer decimal 5 exacto) se redondea al par: 1,005 → 1,00 y 1,015 → 1,02.
    // Con HALF_UP serían 1,01 y 1,02; con HALF_DOWN, 1,00 y 1,01.
    assertThat(Money.of(raw).amount())
        .as("regla: redondeo a 2 decimales HALF_EVEN; %s debe quedar en %s", raw, expected)
        .isEqualByComparingTo(expected);
  }

  @Test
  @DisplayName("Multiplicar un importe redondea el resultado a 2 decimales")
  void should_round_product_to_two_decimals_when_amount_is_multiplied() {
    assertThat(Money.of("10.00").times(new BigDecimal("0.3333")).amount())
        .as("regla: el producto se redondea a 2 decimales HALF_EVEN; 10,00 × 0,3333 = 3,333 → 3,33")
        .isEqualByComparingTo("3.33");
  }
}
