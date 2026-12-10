package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.common.id.Ids;
import com.stratum.common.persistence.AssignedIdEntity;

@Entity
@Table(name = "orders")
class Order extends AssignedIdEntity {

    enum Status { PLACED, CANCELLED }

    @Id
    private UUID id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(nullable = false, updatable = false)
    private BigDecimal total;

    @Column(nullable = false, updatable = false)
    private String currency;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private JsonNode lines;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    protected Order() {
    }

    Order(UUID transactionId, UUID customerId, BigDecimal total, String currency, JsonNode lines, Instant now) {
        this.id = Ids.uuidV7();
        this.transactionId = transactionId;
        this.customerId = customerId;
        this.status = Status.PLACED;
        this.total = total;
        this.currency = currency;
        this.lines = lines;
        this.createdAt = now;
    }

    void cancel(Instant now) {
        if (status == Status.PLACED) {
            status = Status.CANCELLED;
            cancelledAt = now;
        }
    }

    @Override
    public UUID getId() { return id; }
    Status getStatus() { return status; }
}
