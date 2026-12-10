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

/** Synthetic customer owned by the simulated Customer Service. */
@Entity
@Table(name = "customers")
class Customer {

    enum Status { ACTIVE, SUSPENDED, CLOSED }

    @Id
    private UUID id;

    @Column(name = "external_ref", nullable = false)
    private String externalRef;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String email;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "credit_limit", nullable = false)
    private BigDecimal creditLimit;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Customer() {
    }

    UUID getId() { return id; }
    String getExternalRef() { return externalRef; }
    String getName() { return name; }
    String getEmail() { return email; }
    Status getStatus() { return status; }
    BigDecimal getCreditLimit() { return creditLimit; }
}
