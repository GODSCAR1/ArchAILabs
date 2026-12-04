/**
 * Adaptador de salida de mensajería: publica el outbox de saldos de Inventario en {@code
 * inventory.stock-levels} con clave {@code productId} (ADR 0020).
 *
 * <p>Es el único código de Inventario que usa {@code KafkaTemplate}; {@code infrastructure.config}
 * declara el {@code ProducerFactory} y el topic. El núcleo no conoce Kafka.
 */
package com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging;
