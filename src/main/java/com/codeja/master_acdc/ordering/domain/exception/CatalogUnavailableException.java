package com.codeja.master_acdc.ordering.domain.exception;

import org.jspecify.annotations.Nullable;

public final class CatalogUnavailableException extends RuntimeException {
  private static final int DEFAULT_RETRY_AFTER_SECONDS = 1;

  private final int retryAfterSeconds;

  public CatalogUnavailableException(Throwable cause) {
    this(DEFAULT_RETRY_AFTER_SECONDS, cause);
  }

  public CatalogUnavailableException(int retryAfterSeconds) {
    this(retryAfterSeconds, null);
  }

  public CatalogUnavailableException(int retryAfterSeconds, @Nullable Throwable cause) {
    super("Catalog prices are temporarily unavailable", cause);
    this.retryAfterSeconds = Math.max(0, retryAfterSeconds);
  }

  public int retryAfterSeconds() {
    return retryAfterSeconds;
  }
}
