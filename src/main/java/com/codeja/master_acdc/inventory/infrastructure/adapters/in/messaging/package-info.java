/**
 * Adaptador de entrada de mensajería: consume {@code inventory.checkout-commands} con el grupo
 * {@code inventory-checkout}, valida el sobre v1 y llama a los casos de uso de checkout (ADR 0021).
 *
 * <p>También contiene la copia local de la política de fallos de docs/events.md. No importa clases
 * de Pedidos ni usa puertos de salida del dominio: solo traduce y delega.
 */
package com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging;
