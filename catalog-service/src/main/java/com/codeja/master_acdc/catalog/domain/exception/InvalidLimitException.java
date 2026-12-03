package com.codeja.master_acdc.catalog.domain.exception;

/** El límite de la consulta de más vendidos está fuera del rango permitido. */
public class InvalidLimitException extends RuntimeException {

  public InvalidLimitException() {
    super("limit must be between 1 and 100");
  }
}
