package com.stratum.audit.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.audit.AuditLog;
import com.stratum.audit.AuditRecorder;
import com.stratum.common.web.PageRequests;
import com.stratum.common.web.PageResponse;

/** Read-only audit trail. Entries are append-only (enforced by a database trigger); nothing here can change them. */
@RestController
@RequestMapping("/api/v1/audit-logs")
class AuditController {

    record Entry(UUID id, Instant occurredAt, UUID actorId, String actorType, String action, String resourceType,
                 String resourceId, UUID correlationId, String traceId, Map<String, Object> details, String ipAddress) {

        static Entry of(AuditLog a) {
            return new Entry(a.getId(), a.getOccurredAt(), a.getActorId(), a.getActorType(), a.getAction(), a.getResourceType(),
                    a.getResourceId(), a.getCorrelationId(), a.getTraceId(), a.getDetails(), a.getIpAddress());
        }
    }

    private final AuditRecorder audit;

    AuditController(AuditRecorder audit) {
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('AUDIT_READ')")
    PageResponse<Entry> search(@RequestParam(required = false) UUID actorId,
                               @RequestParam(required = false) String action,
                               @RequestParam(required = false) String resourceType,
                               @RequestParam(required = false) String resourceId,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                               @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "50") int size,
                               @RequestParam(required = false) String sort) {
        var pageable = PageRequests.of(page, size, sort, Map.of("occurredAt", "occurredAt", "action", "action"),
                Sort.by(Sort.Direction.DESC, "occurredAt").and(Sort.by(Sort.Direction.DESC, "id")));
        return PageResponse.of(audit.search(new AuditRecorder.Filter(actorId, action, resourceType, resourceId, from, to), pageable),
                Entry::of);
    }
}
