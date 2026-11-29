package com.codeja.master_acdc.catalog.infrastructure.adapters.out.cache;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;

class RedisProductDetailCacheTest {
  @Test
  void should_reject_value_when_it_is_not_a_product_detail() {
    RedisProductDetailCache cache = new RedisProductDetailCache(mock(RedisTemplate.class));

    assertThatThrownBy(() -> cache.put("sku", "wrong type"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> cache.put("sku", null)).isInstanceOf(IllegalArgumentException.class);
  }
}
