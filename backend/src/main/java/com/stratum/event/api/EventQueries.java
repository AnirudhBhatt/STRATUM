package com.stratum.event.api;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.common.web.PageResponse;
import com.stratum.event.consume.DeadLetterEvent;
import com.stratum.event.consume.DeadLetters;
import com.stratum.event.consume.EventLogEntry;
import com.stratum.event.consume.EventLogQueries;

/** Read side for the Event Monitor. */
@Service
@Transactional(readOnly = true)
class EventQueries {

    record Filter(String topic, String consumer, String status, UUID transactionId, Instant from, Instant to) {
    }

    private final EventLogQueries eventLog;
    private final DeadLetters deadLetters;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    EventQueries(EventLogQueries eventLog, DeadLetters deadLetters, JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.eventLog = eventLog;
        this.deadLetters = deadLetters;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    PageResponse<EventViews.Processing> stream(Filter f, Pageable pageable) {
        Specification<EventLogEntry> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (f.topic() != null) p.add(cb.equal(root.get("topic"), f.topic()));
            if (f.consumer() != null) p.add(cb.equal(root.get("consumer"), f.consumer()));
            if (f.status() != null) p.add(cb.equal(root.get("status"), f.status()));
            if (f.transactionId() != null) p.add(cb.equal(root.get("transactionId"), f.transactionId()));
            if (f.from() != null) p.add(cb.greaterThanOrEqualTo(root.get("recordedAt"), f.from()));
            if (f.to() != null) p.add(cb.lessThan(root.get("recordedAt"), f.to()));
            return cb.and(p.toArray(Predicate[]::new));
        };
        return PageResponse.of(eventLog.find(spec, pageable), EventQueries::toView);
    }

    EventViews.Detail detail(UUID eventId) {
        var rows = jdbc.query("""
                        select event_type, topic, status, attempts, created_at, published_at, payload::text
                        from outbox_events where id = ? or headers->>'eventId' = ?
                        order by created_at limit 1""",
                (rs, i) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                        rs.getString(7)},
                eventId, eventId.toString());
        var processing = eventLog.history(eventId).stream().map(EventQueries::toView).toList();
        if (rows.isEmpty() && processing.isEmpty()) {
            throw new ResourceNotFoundException("Event", eventId);
        }
        if (rows.isEmpty()) {   // published long ago and purged from the outbox; history remains
            var first = processing.getFirst();
            return new EventViews.Detail(eventId, first.eventType(), first.topic(), "PURGED", 0, null, null, null, processing);
        }
        Object[] r = rows.getFirst();
        try {
            return new EventViews.Detail(eventId, (String) r[0], (String) r[1], (String) r[2], (Integer) r[3],
                    (Instant) r[4], (Instant) r[5], json.readTree((String) r[6]), processing);
        } catch (Exception e) {
            throw new IllegalStateException("Stored envelope is not JSON", e);
        }
    }

    PageResponse<EventViews.DeadLetter> deadLetters(DeadLetterEvent.Status status, Pageable pageable) {
        return PageResponse.of(deadLetters.list(status, pageable), d -> new EventViews.DeadLetter(d.getId(), d.getEventId(),
                d.getOriginalTopic(), d.getConsumer(), d.getErrorClass(), d.getErrorMessage(), d.getAttempts(),
                d.getStatus().name(), d.getDeadLetteredAt(), d.getResolvedAt(), d.getPayload()));
    }

    EventViews.OutboxSummary outboxSummary() {
        Instant now = clock.instant();
        return jdbc.queryForObject("""
                        select count(*) filter (where status = 'PENDING'),
                               count(*) filter (where status = 'FAILED'),
                               count(*) filter (where status = 'PUBLISHED' and published_at >= ?),
                               min(created_at) filter (where status = 'PENDING'),
                               (select last_error from outbox_events where status = 'FAILED' order by created_at limit 1)
                        from outbox_events""",
                (rs, i) -> {
                    Timestamp oldest = rs.getTimestamp(4);
                    return new EventViews.OutboxSummary(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                            oldest == null ? null : now.toEpochMilli() - oldest.toInstant().toEpochMilli(), rs.getString(5));
                },
                Timestamp.from(now.minusSeconds(3600)));
    }

    private static EventViews.Processing toView(EventLogEntry e) {
        return new EventViews.Processing(e.getId(), e.getEventId(), e.getEventType(), e.getTopic(), e.getPartition(),
                e.getOffset(), e.getConsumer(), e.getTransactionId(), e.getCorrelationId(), e.getStatus(), e.getAttempt(),
                e.getErrorMessage(), e.getLagMs(), e.getOccurredAt(), e.getRecordedAt());
    }
}
