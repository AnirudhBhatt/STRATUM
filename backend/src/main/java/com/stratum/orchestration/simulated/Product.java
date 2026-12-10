package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Synthetic catalogue item. */
@Entity
@Table(name = "products")
class Product {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String sku;

    @Column(nullable = false)
    private String name;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(nullable = false)
    private boolean digital;

    protected Product() {
    }

    UUID getId() { return id; }
    String getSku() { return sku; }
    String getName() { return name; }
    BigDecimal getUnitPrice() { return unitPrice; }
    boolean isDigital() { return digital; }
}
