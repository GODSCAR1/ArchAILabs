package com.codeja.master_acdc.gateway;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.io.EOFException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

/** Clasifica un fallo del gateway: no hubo respuesta HTTP y hay que traducirlo a ProblemDetail. */
final class GatewayFailures {
  private GatewayFailures() {}

  static boolean isCircuitOpen(Throwable failure) {
    return matches(failure, CallNotPermittedException.class);
  }

  static boolean isTimeout(Throwable failure) {
    return matches(failure, HttpTimeoutException.class)
        || matches(failure, SocketTimeoutException.class)
        || matches(failure, TimeoutException.class);
  }

  static boolean isTransport(Throwable failure) {
    return matches(failure, ConnectException.class)
        || matches(failure, UnknownHostException.class)
        || matches(failure, SocketException.class)
        || matches(failure, EOFException.class);
  }

  private static boolean matches(Throwable failure, Class<? extends Throwable> type) {
    for (var cause = failure; cause != null; cause = cause.getCause()) {
      if (type.isInstance(cause)) {
        return true;
      }
    }
    return false;
  }
}
