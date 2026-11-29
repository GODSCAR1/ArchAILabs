package com.codeja.master_acdc.catalog.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.catalog.domain.exception.InvalidPriceRangeException;
import com.codeja.master_acdc.catalog.domain.exception.InvalidProductException;
import com.codeja.master_acdc.catalog.domain.exception.InvalidSortFieldException;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatalogValueObjectsTest {
  private static final ProductSearchOrder ORDER =
      new ProductSearchOrder("name", ProductSearchOrder.Direction.ASC);

  @Test
  void should_reject_category_when_id_or_name_is_missing() {
    assertThatThrownBy(() -> new Category(null, "Category"))
        .isInstanceOf(InvalidProductException.class);
    assertThatThrownBy(() -> new Category(UUID.randomUUID(), null))
        .isInstanceOf(InvalidProductException.class);
    assertThatThrownBy(() -> new Category(UUID.randomUUID(), " "))
        .isInstanceOf(InvalidProductException.class);
  }

  @Test
  void should_reject_rating_when_average_is_missing_or_count_is_negative() {
    assertThatThrownBy(() -> new ProductRating(null, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ProductRating(BigDecimal.ZERO, -1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(ProductRating.empty().count()).isZero();
  }

  @Test
  void should_reject_sort_order_when_field_or_direction_is_missing() {
    assertThatThrownBy(() -> new ProductSearchOrder(null, ProductSearchOrder.Direction.ASC))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ProductSearchOrder("name", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_search_when_pagination_or_order_is_invalid() {
    assertThatThrownBy(() -> criteria(-1, 1, ORDER, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> criteria(0, 0, ORDER, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> criteria(0, 1, null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_search_when_price_range_or_sort_is_invalid() {
    assertThatThrownBy(() -> criteria(0, 1, ORDER, 2L, 1L))
        .isInstanceOf(InvalidPriceRangeException.class);
    var invalid = new ProductSearchOrder("stock", ProductSearchOrder.Direction.ASC);
    assertThatThrownBy(() -> criteria(0, 1, invalid, null, null))
        .isInstanceOf(InvalidSortFieldException.class);
    assertThat(criteria(0, 1, ORDER, 1L, 1L).statuses()).isEmpty();
  }

  private static ProductSearchCriteria criteria(
      int page, int size, ProductSearchOrder order, Long min, Long max) {
    return new ProductSearchCriteria(null, null, min, max, Set.of(), false, page, size, order);
  }
}
