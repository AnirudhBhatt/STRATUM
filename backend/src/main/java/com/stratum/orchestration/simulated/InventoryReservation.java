package com.stratum.orchestration.simulated;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.stratum.common.id.Ids;
import com.stratum.common.persistence.AssignedIdEntity;

@Entity
@Table(name = "inventory_reservations")
class InventoryReservation extends AssignedIdEntity {

    enum Status { RESERVED, RELEASED }

    @Id
    private UUID id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected InventoryReservation() {
    }

    InventoryReservation(UUID transactionId, UUID productId, int quantity, Instant now) {
        this.id = Ids.uuidV7();
        this.transactionId = transactionId;
        this.productId = productId;
        this.quantity = quantity;
        this.status = Status.RESERVED;
        this.createdAt = now;
    }

    void release(Instant now) {
        status = Status.RELEASED;
        releasedAt = now;
    }

    @Override
    public UUID getId() { return id; }
    UUID getProductId() { return productId; }
    int getQuantity() { return quantity; }
    Status getStatus() { return status; }
}
