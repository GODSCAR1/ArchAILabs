package com.codeja.master_acdc.payments.infrastructure.config;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Serializa los tres tramos de una misma saga sin retener una conexión de base de datos durante la
 * llamada a la pasarela. El listener ya procesa una saga en orden; esta puerta protege además a los
 * casos de uso invocados directamente.
 */
final class SagaGate {
  private final ConcurrentMap<UUID, Gate> gates = new ConcurrentHashMap<>();

  <T> T run(UUID sagaId, Supplier<T> action) {
    Gate gate =
        gates.compute(
            sagaId,
            (id, current) -> {
              Gate resolved = current == null ? new Gate() : current;
              resolved.users++;
              return resolved;
            });
    gate.lock.lock();
    try {
      return action.get();
    } finally {
      gate.lock.unlock();
      gates.compute(
          sagaId,
          (id, current) -> {
            if (current == null) {
              return null;
            }
            current.users--;
            return current.users == 0 ? null : current;
          });
    }
  }

  private static final class Gate {
    private final ReentrantLock lock = new ReentrantLock();
    private int users;
  }
}
