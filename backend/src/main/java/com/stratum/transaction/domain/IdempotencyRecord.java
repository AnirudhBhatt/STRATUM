package com.stratum.transaction.domain;

import com.stratum.common.persistence.AssignedIdEntity;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.stratum.common.id.Ids;

/**
 * Binds a caller's idempotency key to the transaction it created. Uniqueness of (user_id, idempotency_key)
 * is enforced by the database, which is what makes concurrent duplicates safe.
 */
@Entity
@Table(name = "idempotency_records")
public class IdempotencyRecord extends AssignedIdEntity {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, updatable = false)
    private String requestHash;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(name = "response_status", nullable = false, updatable = false)
    private short responseStatus;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    protected IdempotencyRecord() {
    }

    public IdempotencyRecord(UUID userId, String idempotencyKey, String requestHash, UUID transactionId,
                             int responseStatus, Instant now, Instant expiresAt) {
        this.id = Ids.uuidV7();
        this.userId = userId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.transactionId = transactionId;
        this.responseStatus = (short) responseStatus;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public boolean matches(String otherHash) {
        return requestHash.equals(otherHash);
    }

    @Override
    public UUID getId() { return id; }

    public UUID getTransactionId() { return transactionId; }
    public String getIdempotencyKey() { return idempotencyKey; }
}
