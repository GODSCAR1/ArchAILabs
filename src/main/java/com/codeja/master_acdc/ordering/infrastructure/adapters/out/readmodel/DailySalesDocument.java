package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import java.math.BigDecimal;
import org.springframework.data.annotation.Id;

record DailySalesDocument(@Id String saleDay, long paidOrderCount, BigDecimal totalAmount) {}
