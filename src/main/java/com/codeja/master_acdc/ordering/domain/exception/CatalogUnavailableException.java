package com.codeja.master_acdc.ordering.domain.exception;

public final class CatalogUnavailableException extends RuntimeException {
  public CatalogUnavailableException(Throwable cause) {
    super("Catalog prices are temporarily unavailable", cause);
  }
}
