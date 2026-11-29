package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import java.util.UUID;

record CatalogPriceMongoView(UUID id, String sku, long price) {}
