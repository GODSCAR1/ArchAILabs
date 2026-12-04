package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** Disparador opcional de la pasada legada al arrancar; su propiedad lo activa a mano. */
public final class LegacyOrderProjectionStartupRunner implements ApplicationRunner {
  private static final Logger LOG =
      LoggerFactory.getLogger(LegacyOrderProjectionStartupRunner.class);

  private final LegacyOrderProjectionPass pass;

  public LegacyOrderProjectionStartupRunner(LegacyOrderProjectionPass pass) {
    this.pass = pass;
  }

  @Override
  public void run(ApplicationArguments args) {
    int rejected = pass.run();
    LOG.info("Legacy order projection pass finished with {} rejected events", rejected);
  }
}
