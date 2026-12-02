package com.codeja.master_acdc.ordering.application.port;

public interface OrderProjectionControl {
  boolean enabled();

  void setEnabled(boolean enabled);

  void execute(Runnable batch);

  void pauseAndRun(Runnable maintenance);
}
