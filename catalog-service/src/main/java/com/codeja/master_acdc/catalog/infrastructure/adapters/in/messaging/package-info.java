/**
 * Adaptador de entrada de mensajería: consume los eventos de Pedidos desde Kafka, los traduce a un
 * comando del núcleo y los proyecta en la vista de ventas.
 *
 * <p>Es el único paquete que declara listeners de Kafka ({@code @KafkaListener}); el núcleo de
 * catalog no conoce Kafka. El mensaje no mapea datos personales del cliente (ADR 0019).
 */
package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;
