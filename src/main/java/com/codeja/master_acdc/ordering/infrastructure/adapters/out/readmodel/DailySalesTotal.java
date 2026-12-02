package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import java.math.BigDecimal;
import org.springframework.data.mongodb.core.mapping.Field;

record DailySalesTotal(@Field("_id") String saleDay, long paidOrderCount, BigDecimal totalAmount) {}
