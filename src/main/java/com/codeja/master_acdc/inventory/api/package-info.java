/**
 * API pública de inventario para otros módulos (fachada de reserva y liberación).
 *
 * <p>{@code ordering.infrastructure} usa la API e {@code identity.infrastructure} implementa {@code
 * ServiceTokens} (ADR 0017). {@code StockProjection} reenlista el saldo en el outbox propio; desde
 * el lab S24 no llama a Catálogo: el saldo viaja por {@code inventory.stock-levels} (ADR 0020).
 */
package com.codeja.master_acdc.inventory.api;
