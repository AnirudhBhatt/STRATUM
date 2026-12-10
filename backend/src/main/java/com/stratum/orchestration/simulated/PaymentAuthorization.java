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

import com.stratum.common.id.Ids;
import com.stratum.common.persistence.AssignedIdEntity;

@Entity
@Table(name = "payment_authorizations")
class PaymentAuthorization extends AssignedIdEntity {

    enum Status { AUTHORIZED, VOIDED }

    @Id
    private UUID id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(nullable = false, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(name = "token_ref", nullable = false, updatable = false)
    private String tokenRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "authorized_at", nullable = false, updatable = false)
    private Instant authorizedAt;

    @Column(name = "voided_at")
    private Instant voidedAt;

    protected PaymentAuthorization() {
    }

    PaymentAuthorization(UUID transactionId, BigDecimal amount, String currency, String tokenRef, Instant now) {
        this.id = Ids.uuidV7();
        this.transactionId = transactionId;
        this.amount = amount;
        this.currency = currency;
        this.tokenRef = tokenRef;
        this.status = Status.AUTHORIZED;
        this.authorizedAt = now;
    }

    void voidAuthorization(Instant now) {
        if (status == Status.AUTHORIZED) {
            status = Status.VOIDED;
            voidedAt = now;
        }
    }

    @Override
    public UUID getId() { return id; }
    Status getStatus() { return status; }
}
