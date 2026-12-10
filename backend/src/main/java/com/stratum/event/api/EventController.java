package com.stratum.event.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.web.PageRequests;
import com.stratum.common.web.PageResponse;
import com.stratum.event.consume.DeadLetterEvent;
import com.stratum.event.consume.DeadLetters;

@RestController
@RequestMapping("/api/v1/events")
class EventController {

    record DiscardRequest(@NotBlank @Size(max = 500) String reason) {
    }

    private final EventQueries queries;
    private final DeadLetters deadLetters;

    EventController(EventQueries queries, DeadLetters deadLetters) {
        this.queries = queries;
        this.deadLetters = deadLetters;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('EVENT_READ')")
    PageResponse<EventViews.Processing> stream(
            @RequestParam(required = false) String topic,
            @RequestParam(required = false) String consumer,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID transactionId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        var pageable = PageRequests.of(page, size, null, Map.of(), Sort.by(Sort.Direction.DESC, "recordedAt"));
        return queries.stream(new EventQueries.Filter(topic, consumer, status, transactionId, from, to), pageable);
    }

    @GetMapping("/{eventId}")
    @PreAuthorize("hasAuthority('EVENT_READ')")
    EventViews.Detail detail(@PathVariable UUID eventId) {
        return queries.detail(eventId);
    }

    @GetMapping("/dead-letter")
    @PreAuthorize("hasAuthority('EVENT_READ')")
    PageResponse<EventViews.DeadLetter> deadLetters(@RequestParam(required = false) DeadLetterEvent.Status status,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "25") int size) {
        return queries.deadLetters(status, PageRequests.of(page, size, null, Map.of(),
                Sort.by(Sort.Direction.DESC, "deadLetteredAt")));
    }

    @PostMapping("/dead-letter/{id}/replay")
    @PreAuthorize("hasAuthority('EVENT_REPLAY')")
    ResponseEntity<Void> replay(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        deadLetters.replay(id, user.id());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/dead-letter/{id}/discard")
    @PreAuthorize("hasAuthority('EVENT_REPLAY')")
    ResponseEntity<Void> discard(@PathVariable UUID id, @Valid @RequestBody DiscardRequest request,
                                 @AuthenticationPrincipal AuthenticatedUser user) {
        deadLetters.discard(id, request.reason(), user.id());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/outbox/summary")
    @PreAuthorize("hasAuthority('EVENT_READ')")
    EventViews.OutboxSummary outboxSummary() {
        return queries.outboxSummary();
    }
}
