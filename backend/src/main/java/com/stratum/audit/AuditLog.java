package com.stratum.audit;

import com.stratum.common.persistence.AssignedIdEntity;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Append-only audit record. Immutable in Hibernate and protected by a database trigger. */
@Entity
@Immutable
@Table(name = "audit_logs")
public class AuditLog extends AssignedIdEntity {

    @Id
    private UUID id;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_type", nullable = false)
    private String actorType;

    @Column(nullable = false)
    private String action;

    @Column(name = "resource_type", nullable = false)
    private String resourceType;

    @Column(name = "resource_id", nullable = false)
    private String resourceId;

    @Column(name = "correlation_id")
    private UUID correlationId;

    @Column(name = "trace_id")
    private String traceId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> details;

    @Column(name = "ip_address")
    private String ipAddress;

    protected AuditLog() {
    }

    AuditLog(UUID id, Instant occurredAt, UUID actorId, String action, String resourceType, String resourceId,
             UUID correlationId, String traceId, Map<String, Object> details, String ipAddress) {
        this.id = id;
        this.occurredAt = occurredAt;
        this.actorId = actorId;
        this.actorType = actorId == null ? "SYSTEM" : "USER";
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.correlationId = correlationId;
        this.traceId = traceId;
        this.details = details;
        this.ipAddress = ipAddress;
    }

    @Override
    public UUID getId() { return id; }
    public Instant getOccurredAt() { return occurredAt; }
    public UUID getActorId() { return actorId; }
    public String getActorType() { return actorType; }
    public String getAction() { return action; }
    public String getResourceType() { return resourceType; }
    public String getResourceId() { return resourceId; }
    public UUID getCorrelationId() { return correlationId; }
    public String getTraceId() { return traceId; }
    public Map<String, Object> getDetails() { return details; }
    public String getIpAddress() { return ipAddress; }
}
