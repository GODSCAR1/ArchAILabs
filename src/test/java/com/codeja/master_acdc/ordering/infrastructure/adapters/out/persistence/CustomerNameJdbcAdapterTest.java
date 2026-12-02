package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class CustomerNameJdbcAdapterTest {
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void should_return_optional_name_when_customer_is_present_or_absent(boolean present)
      throws Exception {
    UUID id = UUID.randomUUID();
    var jdbc = mock(JdbcTemplate.class);
    var expected = present ? java.util.Optional.of("Cliente") : java.util.Optional.<String>empty();
    when(jdbc.query(contains("select name from customers"), any(ResultSetExtractor.class), eq(id)))
        .thenReturn(expected);
    assertThat(new CustomerNameJdbcAdapter(jdbc).findById(id)).isEqualTo(expected);
  }
}
