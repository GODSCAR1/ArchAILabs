package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "stock")
public class StockJpaEntity {

  @Id
  @Column(name = "product_id")
  private UUID productId;

  @Column(nullable = false)
  private int available;

  @Column(name = "stock_version", nullable = false)
  private long stockVersion;

  protected StockJpaEntity() {}

  public StockJpaEntity(UUID productId, int available) {
    this(productId, available, 1);
  }

  public StockJpaEntity(UUID productId, int available, long stockVersion) {
    this.productId = productId;
    this.available = available;
    this.stockVersion = stockVersion;
  }

  UUID productId() {
    return productId;
  }

  int available() {
    return available;
  }

  long stockVersion() {
    return stockVersion;
  }

  void update(int available, long stockVersion) {
    this.available = available;
    this.stockVersion = stockVersion;
  }
}
