package com.codeja.master_acdc.inventory.infrastructure.adapters.out.http;

import com.codeja.master_acdc.inventory.api.StockProjection;
import com.codeja.master_acdc.inventory.domain.port.StockAvailability;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

public final class StockProjectionAdapter implements StockProjection {
  private static final Logger LOG = LoggerFactory.getLogger(StockProjectionAdapter.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final StockAvailability stock;
  private final CatalogStockClient catalog;

  public StockProjectionAdapter(StockAvailability stock, CatalogStockClient catalog) {
    this.stock = stock;
    this.catalog = catalog;
  }

  @Override
  public void publish(List<UUID> productIds) {
    if (productIds.isEmpty()) {
      return;
    }
    var availability = stock.findByProductIds(productIds);
    try {
      catalog.publish(
          productIds.stream()
              .distinct()
              .map(id -> new CatalogStockClient.StockEntry(id, availability.getOrDefault(id, 0)))
              .toList());
    } catch (RestClientResponseException failure) {
      throw sanitized(failure);
    }
  }

  private static RestClientException sanitized(RestClientResponseException failure) {
    String type = problemType(failure);
    if (type.isEmpty()) {
      LOG.error("Stock publication failed: HTTP {}", failure.getStatusCode().value());
    } else {
      LOG.error(
          "Stock publication failed: HTTP {}, type {}", failure.getStatusCode().value(), type);
    }
    var sanitized = new RestClientException("Stock publication failed");
    sanitized.setStackTrace(failure.getStackTrace());
    return sanitized;
  }

  private static String problemType(RestClientResponseException failure) {
    try {
      return JSON.readTree(failure.getResponseBodyAsByteArray()).path("type").asText("");
    } catch (JacksonException malformed) {
      return "";
    }
  }
}
