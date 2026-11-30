package com.codeja.master_acdc.ordering.domain.exception;

public final class CatalogCallFailedException extends RuntimeException {
  public CatalogCallFailedException(Throwable cause) {
    super("Catalog prices request failed", cause);
  }
}
