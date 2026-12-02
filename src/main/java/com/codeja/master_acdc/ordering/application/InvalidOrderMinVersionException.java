package com.codeja.master_acdc.ordering.application;

public final class InvalidOrderMinVersionException extends IllegalArgumentException {
  public InvalidOrderMinVersionException() {
    super("minVersion must be a positive integer up to 2147483647");
  }

  public InvalidOrderMinVersionException(NumberFormatException cause) {
    super("minVersion must be a positive integer up to 2147483647", cause);
  }
}
