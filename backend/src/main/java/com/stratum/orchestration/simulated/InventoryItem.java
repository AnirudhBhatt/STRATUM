package com.stratum.orchestration.simulated;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "inventory_items")
class InventoryItem {

    @Id
    @Column(name = "product_id")
    private UUID productId;

    @Column(name = "on_hand", nullable = false)
    private int onHand;

    @Column(nullable = false)
    private int reserved;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected InventoryItem() {
    }

    int available() {
        return onHand - reserved;
    }

    void reserve(int quantity, Instant now) {
        if (quantity > available()) {
            throw new IllegalStateException("reserve beyond availability must be checked by the caller");
        }
        reserved += quantity;
        updatedAt = now;
    }

    void release(int quantity, Instant now) {
        reserved = Math.max(0, reserved - quantity);
        updatedAt = now;
    }

    UUID getProductId() { return productId; }
    int getOnHand() { return onHand; }
    int getReserved() { return reserved; }
}
