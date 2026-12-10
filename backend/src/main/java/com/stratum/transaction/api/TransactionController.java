package com.stratum.transaction.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;

import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.web.PageRequests;
import com.stratum.common.web.PageResponse;
import com.stratum.transaction.TransactionQueries;
import com.stratum.transaction.TransactionService;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionType;

@RestController
@RequestMapping("/api/v1/transactions")
class TransactionController {

    static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Map<String, String> SORTABLE = Map.of(
            "createdAt", "createdAt",
            "updatedAt", "updatedAt",
            "amount", "amount",
            "status", "status",
            "reference", "reference");

    private final TransactionService service;
    private final TransactionQueries queries;

    TransactionController(TransactionService service, TransactionQueries queries) {
        this.service = service;
        this.queries = queries;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('TRANSACTION_CREATE')")
    ResponseEntity<TransactionViews.Detail> create(
            @RequestHeader(IDEMPOTENCY_HEADER)
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,80}", message = "must be 8-80 characters of letters, digits, . _ : -")
            String idempotencyKey,
            @Valid @RequestBody CreateTransactionRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        var outcome = service.create(request, idempotencyKey, user);
        var body = queries.detail(outcome.transactionId());
        if (outcome.replayed()) {
            return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(body);
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/transactions/" + body.id()))
                .body(body);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    PageResponse<TransactionViews.Summary> list(
            @RequestParam(required = false) Set<TransactionStatus> status,
            @RequestParam(required = false) TransactionType type,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean hasFailure,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort) {
        var pageable = PageRequests.of(page, size, sort, SORTABLE,
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        return queries.list(new TransactionQueries.Filter(status, type, from, to, q, hasFailure), pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    TransactionViews.Detail detail(@PathVariable UUID id) {
        return queries.detail(id);
    }

    @GetMapping("/{id}/timeline")
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    List<TransactionViews.TimelineEntry> timeline(@PathVariable UUID id) {
        return queries.timeline(id);
    }

    @GetMapping("/{id}/steps")
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    List<TransactionViews.Step> steps(@PathVariable UUID id) {
        return queries.steps(id);
    }
}
