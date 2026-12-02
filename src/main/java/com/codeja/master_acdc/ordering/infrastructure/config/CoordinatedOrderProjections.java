package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionControl;
import java.util.concurrent.locks.ReentrantReadWriteLock;

final class CoordinatedOrderProjections implements OrderProjectionControl {
  private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
  private volatile boolean enabled;

  CoordinatedOrderProjections(boolean enabled) {
    this.enabled = enabled;
  }

  @Override
  public boolean enabled() {
    return enabled;
  }

  @Override
  public void setEnabled(boolean enabled) {
    lock.writeLock().lock();
    try {
      this.enabled = enabled;
    } finally {
      lock.writeLock().unlock();
    }
  }

  @Override
  public void execute(Runnable batch) {
    lock.readLock().lock();
    try {
      if (enabled) {
        batch.run();
      }
    } finally {
      lock.readLock().unlock();
    }
  }

  @Override
  public void pauseAndRun(Runnable maintenance) {
    lock.writeLock().lock();
    try {
      maintenance.run();
    } finally {
      lock.writeLock().unlock();
    }
  }
}
