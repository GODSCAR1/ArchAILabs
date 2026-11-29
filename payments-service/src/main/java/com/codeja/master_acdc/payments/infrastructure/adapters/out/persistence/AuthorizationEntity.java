package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "authorizations", schema = "payments")
class AuthorizationEntity {
  @Id private UUID id;

  @Column(nullable = false)
  private String subject;

  @Column(name = "idempotency_key", nullable = false)
  private String key;

  @Column(nullable = false)
  private BigDecimal amount;

  @Column(nullable = false)
  private String currency;

  @Column(nullable = false)
  private String result;

  protected AuthorizationEntity() {}

  BigDecimal amount() {
    return amount;
  }

  String currency() {
    return currency;
  }

  String result() {
    return result;
  }
}
