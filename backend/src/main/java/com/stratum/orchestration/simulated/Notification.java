package com.stratum.orchestration.simulated;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.stratum.common.id.Ids;
import com.stratum.common.persistence.AssignedIdEntity;

/** A notification STRATUM would send. It is recorded only; no email or SMS ever leaves the system. */
@Entity
@Table(name = "notifications")
class Notification extends AssignedIdEntity {

    @Id
    private UUID id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(nullable = false, updatable = false)
    private String channel;

    @Column(nullable = false, updatable = false)
    private String template;

    @Column(nullable = false, updatable = false)
    private String recipient;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Notification() {
    }

    Notification(UUID transactionId, String template, String recipient, Instant now) {
        this.id = Ids.uuidV7();
        this.transactionId = transactionId;
        this.channel = "EMAIL";
        this.template = template;
        this.recipient = recipient;
        this.createdAt = now;
    }

    @Override
    public UUID getId() { return id; }
}
