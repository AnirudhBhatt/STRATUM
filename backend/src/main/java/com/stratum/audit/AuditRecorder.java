package com.stratum.audit;

import java.time.Instant;
import java.util.ArrayList;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.common.id.Ids;
import com.stratum.common.web.CorrelationIdFilter;

/**
 * Records security- and business-relevant actions. Joins the caller's database transaction, so an
 * audited state change and its audit row commit or roll back together.
 */
@Service
public class AuditRecorder {

    private final AuditLogRepository repository;
    private final Clock clock;

    AuditRecorder(AuditLogRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public void record(UUID actorId, String action, String resourceType, String resourceId,
                       Map<String, Object> details, String ipAddress) {
        // traceId is put in the MDC by Micrometer Tracing for the current span; absent when tracing is off.
        repository.save(new AuditLog(Ids.uuidV7(), clock.instant(), actorId, action, resourceType, resourceId,
                CorrelationIdFilter.current(), org.slf4j.MDC.get("traceId"), details, ipAddress));
    }

    @Transactional
    public void record(UUID actorId, String action, String resourceType, String resourceId, Map<String, Object> details) {
        record(actorId, action, resourceType, resourceId, details, null);
    }

    public record Filter(UUID actorId, String action, String resourceType, String resourceId, Instant from, Instant to) {
    }

    /** Filtered, paged read for the audit API. */
    @Transactional(readOnly = true)
    public Page<AuditLog> search(Filter f, Pageable pageable) {
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (f.actorId() != null) p.add(cb.equal(root.get("actorId"), f.actorId()));
            if (f.action() != null) p.add(cb.equal(root.get("action"), f.action()));
            if (f.resourceType() != null) p.add(cb.equal(root.get("resourceType"), f.resourceType()));
            if (f.resourceId() != null) p.add(cb.equal(root.get("resourceId"), f.resourceId()));
            if (f.from() != null) p.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), f.from()));
            if (f.to() != null) p.add(cb.lessThan(root.get("occurredAt"), f.to()));
            return cb.and(p.toArray(Predicate[]::new));
        };
        return repository.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public List<AuditLog> historyOf(String resourceType, String resourceId) {
        return repository.findByResourceTypeAndResourceIdOrderByOccurredAtAsc(resourceType, resourceId);
    }
}
