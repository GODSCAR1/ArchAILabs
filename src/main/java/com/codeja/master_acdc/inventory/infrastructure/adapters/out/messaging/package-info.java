/**
 * Adaptador de salida de mensajería: publica el outbox de saldos de Inventario en {@code
 * inventory.stock-levels} (ADR 0020) y las respuestas durables del checkout en {@code
 * ordering.checkout-replies} con clave {@code sagaId} (ADR 0021).
 *
 * <p>Es el único código de Inventario que usa {@code KafkaTemplate}; {@code infrastructure.config}
 * declara los {@code ProducerFactory} y los topics. El núcleo no conoce Kafka.
 */
package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;
