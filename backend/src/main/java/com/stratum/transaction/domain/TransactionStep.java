package com.stratum.transaction.domain;

import com.stratum.common.persistence.AssignedIdEntity;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.databind.JsonNode;
import com.stratum.common.id.Ids;

/** One Saga step of a transaction. Execution behaviour is added with the orchestration engine (Phase 3). */
@Entity
@Table(name = "transaction_steps")
public class TransactionStep extends AssignedIdEntity {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, updatable = false)
    private Transaction transaction;

    @Column(nullable = false, updatable = false)
    private short sequence;

    @Enumerated(EnumType.STRING)
    @Column(name = "step_type", nullable = false, updatable = false)
    private StepType stepType;

    @Column(name = "service_code", nullable = false, updatable = false)
    private String serviceCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private StepStatus status;

    @Column(nullable = false, updatable = false)
    private boolean compensable;

    @Column(nullable = false)
    private short attempts;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "failure_code")
    private String failureCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_class")
    private FailureClass failureClass;

    @Column(name = "failure_message")
    private String failureMessage;

    @Column(name = "compensation_attempts", nullable = false)
    private short compensationAttempts;

    @Column(name = "compensated_at")
    private Instant compensatedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    private JsonNode output;

    @Version
    private long version;

    protected TransactionStep() {
    }

    TransactionStep(Transaction transaction, short sequence, StepType stepType, boolean skipped) {
        this.id = Ids.uuidV7();
        this.transaction = transaction;
        this.sequence = sequence;
        this.stepType = stepType;
        this.serviceCode = stepType.serviceCode();
        this.compensable = stepType.compensable() && !skipped;
        this.status = skipped ? StepStatus.SKIPPED : StepStatus.PENDING;
    }

    /** A new attempt begins. Earlier failure details stay until the attempt resolves, for the timeline. */
    public void start(Instant now) {
        requireStatus(StepStatus.PENDING, StepStatus.RUNNING, StepStatus.FAILED);
        status = StepStatus.RUNNING;
        attempts++;
        if (startedAt == null) {
            startedAt = now;
        }
    }

    public void succeed(JsonNode output, Instant now) {
        requireStatus(StepStatus.RUNNING);
        status = StepStatus.SUCCEEDED;
        completedAt = now;
        this.output = output;
        failureCode = null;
        failureClass = null;
        failureMessage = null;
    }

    /** Records a failed attempt. {@code giveUp} marks the step FAILED; otherwise it will be retried. */
    public void fail(String code, FailureClass failureClass, String message, boolean giveUp, Instant now) {
        requireStatus(StepStatus.RUNNING);
        this.failureCode = code;
        this.failureClass = failureClass;
        this.failureMessage = truncate(message);
        if (giveUp) {
            status = StepStatus.FAILED;
            completedAt = now;
        }
    }

    public void startCompensation() {
        requireStatus(StepStatus.SUCCEEDED, StepStatus.COMPENSATING, StepStatus.COMPENSATION_FAILED);
        status = StepStatus.COMPENSATING;
        compensationAttempts++;
    }

    public void compensated(Instant now) {
        requireStatus(StepStatus.COMPENSATING);
        status = StepStatus.COMPENSATED;
        compensatedAt = now;
    }

    public void compensationFailed(String code, String message, boolean giveUp) {
        requireStatus(StepStatus.COMPENSATING);
        this.failureCode = code;
        this.failureClass = FailureClass.TRANSIENT;
        this.failureMessage = truncate(message);
        if (giveUp) {
            status = StepStatus.COMPENSATION_FAILED;
        }
    }

    private void requireStatus(StepStatus... allowed) {
        for (StepStatus s : allowed) {
            if (status == s) {
                return;
            }
        }
        throw new IllegalStateException("Step " + stepType + " is " + status + "; expected one of " + java.util.Arrays.toString(allowed));
    }

    private static String truncate(String message) {
        return message == null || message.length() <= 1000 ? message : message.substring(0, 1000);
    }

    @Override
    public UUID getId() { return id; }
    public Transaction getTransaction() { return transaction; }
    public short getSequence() { return sequence; }
    public StepType getStepType() { return stepType; }
    public String getServiceCode() { return serviceCode; }
    public StepStatus getStatus() { return status; }
    public boolean isCompensable() { return compensable; }
    public short getAttempts() { return attempts; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public String getFailureCode() { return failureCode; }
    public FailureClass getFailureClass() { return failureClass; }
    public String getFailureMessage() { return failureMessage; }
    public short getCompensationAttempts() { return compensationAttempts; }
    public Instant getCompensatedAt() { return compensatedAt; }
    public JsonNode getOutput() { return output; }
}
