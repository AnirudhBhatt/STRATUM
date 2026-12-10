package com.stratum.transaction.domain;

import com.stratum.common.persistence.AssignedIdEntity;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.common.id.Ids;

/**
 * Aggregate root of a business transaction. State changes only through {@link #transitionTo}, which
 * enforces the lifecycle; {@code @Version} makes concurrent writers fail instead of overwriting each other.
 */
@Entity
@Table(name = "transactions")
public class Transaction extends AssignedIdEntity {

    @Id
    private UUID id;

    @Column(nullable = false, updatable = false)
    private String reference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private TransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionStatus status;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(nullable = false, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(name = "correlation_id", nullable = false, updatable = false)
    private UUID correlationId;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private Scenario scenario;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_payload", nullable = false, updatable = false)
    private JsonNode requestPayload;

    @Column(name = "failure_code")
    private String failureCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_class")
    private FailureClass failureClass;

    @Column(name = "failure_message")
    private String failureMessage;

    @Column(name = "recovery_attempts", nullable = false)
    private int recoveryAttempts;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "heartbeat_at")
    private Instant heartbeatAt;

    @Version
    private long version;

    @OneToMany(mappedBy = "transaction", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sequence ASC")
    private List<TransactionStep> steps = new ArrayList<>();

    protected Transaction() {
    }

    private Transaction(TransactionType type, UUID customerId, BigDecimal amount, String currency, UUID correlationId,
                        UUID createdBy, Scenario scenario, JsonNode requestPayload, Instant now) {
        this.id = Ids.uuidV7();
        this.reference = Ids.transactionReference();
        this.type = type;
        this.status = TransactionStatus.CREATED;
        this.customerId = customerId;
        this.amount = amount;
        this.currency = currency;
        this.correlationId = correlationId;
        this.createdBy = createdBy;
        this.scenario = scenario;
        this.requestPayload = requestPayload;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Creates a transaction in CREATED with its full step plan. */
    public static Transaction create(TransactionType type, UUID customerId, BigDecimal amount, String currency,
                                     UUID correlationId, UUID createdBy, Scenario scenario, JsonNode requestPayload,
                                     Instant now) {
        var tx = new Transaction(type, customerId, amount, currency, correlationId, createdBy, scenario, requestPayload, now);
        short sequence = 1;
        for (StepType stepType : type.plan()) {
            tx.steps.add(new TransactionStep(tx, sequence++, stepType, type.skips(stepType)));
        }
        return tx;
    }

    /**
     * Moves to {@code target} if the lifecycle allows it. Sets start, completion and heartbeat timestamps
     * as a side effect so they can never disagree with the status.
     */
    public void transitionTo(TransactionStatus target, Instant now) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalStateTransitionException(reference, status, target);
        }
        if (startedAt == null && target != TransactionStatus.CREATED) {
            startedAt = now;
        }
        status = target;
        updatedAt = now;
        heartbeatAt = target.isInFlight() ? now : null;
        if (target.isTerminal()) {
            completedAt = now;
        }
    }

    public TransactionStep step(StepType type) {
        return steps.stream().filter(s -> s.getStepType() == type).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(reference + " has no step " + type));
    }

    /** Proves liveness of the executing worker; the stall detector looks for in-flight rows with stale heartbeats. */
    public void heartbeat(Instant now) {
        if (status.isInFlight()) {
            heartbeatAt = now;
            updatedAt = now;
        }
    }

    public void incrementRecoveryAttempts() {
        recoveryAttempts++;
    }

    /** Recovery is continuing the Saga; the failure that parked it stays in the audit trail and step history. */
    public void clearFailure() {
        this.failureCode = null;
        this.failureClass = null;
        this.failureMessage = null;
    }

    public void recordFailure(String code, FailureClass failureClass, String message) {
        this.failureCode = code;
        this.failureClass = failureClass;
        this.failureMessage = message == null || message.length() <= 1000 ? message : message.substring(0, 1000);
    }

    /** Wall-clock duration so far, or total duration once finished; empty until execution starts. */
    public Duration duration(Instant now) {
        if (startedAt == null) {
            return null;
        }
        return Duration.between(startedAt, completedAt != null ? completedAt : now);
    }

    @Override
    public UUID getId() { return id; }
    public String getReference() { return reference; }
    public TransactionType getType() { return type; }
    public TransactionStatus getStatus() { return status; }
    public UUID getCustomerId() { return customerId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public UUID getCorrelationId() { return correlationId; }
    public UUID getCreatedBy() { return createdBy; }
    public Scenario getScenario() { return scenario; }
    public JsonNode getRequestPayload() { return requestPayload; }
    public String getFailureCode() { return failureCode; }
    public FailureClass getFailureClass() { return failureClass; }
    public String getFailureMessage() { return failureMessage; }
    public int getRecoveryAttempts() { return recoveryAttempts; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getHeartbeatAt() { return heartbeatAt; }
    public long getVersion() { return version; }
    public List<TransactionStep> getSteps() { return Collections.unmodifiableList(steps); }
}
