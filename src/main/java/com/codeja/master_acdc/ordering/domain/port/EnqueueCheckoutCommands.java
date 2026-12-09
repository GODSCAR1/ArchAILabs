package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import java.util.List;

/** Puerto de salida para registrar comandos remotos durables, sin publicarlos todavía. */
public interface EnqueueCheckoutCommands {

  /** Recibe solo comandos remotos; los comandos locales los aplica el propio coordinador. */
  void enqueue(List<CheckoutCommand> commands);
}
