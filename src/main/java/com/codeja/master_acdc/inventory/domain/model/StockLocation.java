package com.codeja.master_acdc.inventory.domain.model;

import jakarta.persistence.Embeddable;

/** Ubicación del stock en el almacén. */
@Embeddable
public record StockLocation(String warehouse, String shelf) {}
