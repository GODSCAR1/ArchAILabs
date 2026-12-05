package com.mongodb;

/** Stub de test: Pagos no depende del driver de Mongo y reconoce la familia por su nombre. */
public class MongoSocketException extends RuntimeException {
  public MongoSocketException(String message) {
    super(message);
  }
}
