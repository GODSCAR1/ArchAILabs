package com.codeja.master_acdc.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.catalog.domain.exception.InvalidLimitException;
import com.codeja.master_acdc.catalog.domain.model.ProductSales;
import com.codeja.master_acdc.catalog.domain.port.BestSellersRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FindBestSellersServiceTest {
  private final BestSellersRepository repository = mock(BestSellersRepository.class);
  private final FindBestSellersService service = new FindBestSellersService(repository);

  @Test
  void should_delegate_to_repository_when_limit_is_within_range() {
    List<ProductSales> ranking =
        List.of(new ProductSales(UUID.randomUUID(), 5, 2, Instant.parse("2026-12-03T10:15:30Z")));
    when(repository.findTop(10)).thenReturn(ranking);

    assertThat(service.bestSellers(10)).isEqualTo(ranking);
    verify(repository).findTop(10);
  }

  @Test
  void should_reject_limit_when_it_is_out_of_range() {
    assertThatThrownBy(() -> service.bestSellers(0)).isInstanceOf(InvalidLimitException.class);
    assertThatThrownBy(() -> service.bestSellers(101)).isInstanceOf(InvalidLimitException.class);
  }
}
