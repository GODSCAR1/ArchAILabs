package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import java.util.UUID;

record CatalogProductSummaryMongoView(UUID id, String sku, String name) {}
