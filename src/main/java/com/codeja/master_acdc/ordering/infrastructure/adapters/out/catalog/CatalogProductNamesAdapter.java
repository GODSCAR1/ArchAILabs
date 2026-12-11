package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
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

public class CatalogProductNamesAdapter implements FindProductNames {
  private static final Logger LOG = LoggerFactory.getLogger(CatalogProductNamesAdapter.class);
  private final CatalogProductsClient client;

  public CatalogProductNamesAdapter(CatalogProductsClient client) {
    this.client = client;
  }

  @Override
  @CircuitBreaker(name = "catalog", fallbackMethod = "noNames")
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
        return Optional.empty();
      }
      LOG.warn("Catalog product names unavailable: HTTP {}", ex.getStatusCode().value());
      throw new CatalogUnavailableException(ex);
    } catch (RestClientException ex) {
      LOG.warn("Catalog product names unavailable: {}", ex.getClass().getSimpleName());
      throw new CatalogUnavailableException(ex);
    }
  }

  /** Un fallo de nombres no impide crear el pedido: el nombre se rellena al leer el catálogo. */
  Optional<Map<UUID, String>> noNames(List<UUID> ids, CatalogUnavailableException failure) {
    return Optional.empty();
  }

  Optional<Map<UUID, String>> noNames(List<UUID> ids, CallNotPermittedException rejection) {
    return Optional.empty();
  }
}
