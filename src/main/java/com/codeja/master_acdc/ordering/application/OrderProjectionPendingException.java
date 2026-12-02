package com.codeja.master_acdc.ordering.application;

public final class OrderProjectionPendingException extends IllegalStateException {
  public OrderProjectionPendingException() {
    super("order projection has not reached the requested version");
  }
}
