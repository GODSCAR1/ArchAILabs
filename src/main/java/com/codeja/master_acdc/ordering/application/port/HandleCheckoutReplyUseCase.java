package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;

/** Caso de uso que aplica una respuesta de un participante a su compra. */
public interface HandleCheckoutReplyUseCase {

  void handle(CheckoutReply reply);
}
