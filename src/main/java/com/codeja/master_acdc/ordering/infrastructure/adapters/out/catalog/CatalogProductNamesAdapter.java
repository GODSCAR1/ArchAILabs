package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

public final class CatalogProductNamesAdapter implements FindProductNames {
  private static final Logger LOG = LoggerFactory.getLogger(CatalogProductNamesAdapter.class);
  private final CatalogProductsClient client;

  public CatalogProductNamesAdapter(CatalogProductsClient client) {
    this.client = client;
  }

  @Override
  public Optional<Map<UUID, String>> findByIds(List<UUID> ids) {
    if (ids.isEmpty()) {
      return Optional.of(Map.of());
    }
    try {
      Map<UUID, String> names = new HashMap<>();
      Set<UUID> seen = new HashSet<>();
      for (var product : client.products(ids)) {
        if (seen.add(product.id()) && product.name() != null) {
          names.put(product.id(), product.name());
        }
      }
      return Optional.of(Map.copyOf(names));
    } catch (RestClientResponseException ex) {
      if (ex.getStatusCode().is4xxClientError()) {
        LOG.error("Catalog product names request failed: HTTP {}", ex.getStatusCode().value());
      } else {
        LOG.warn("Catalog product names unavailable: HTTP {}", ex.getStatusCode().value());
      }
      return Optional.empty();
    } catch (RestClientException ex) {
      LOG.warn("Catalog product names unavailable: {}", ex.getClass().getSimpleName());
      return Optional.empty();
    }
  }
}
