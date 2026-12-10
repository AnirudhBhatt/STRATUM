package com.stratum.event.consume;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read access to processing history for the event API, keeping the repository private to this package. */
@Service
@Transactional(readOnly = true)
public class EventLogQueries {

    private final EventLogRepository repository;

    EventLogQueries(EventLogRepository repository) {
        this.repository = repository;
    }

    public Page<EventLogEntry> find(Specification<EventLogEntry> spec, Pageable pageable) {
        return repository.findAll(spec, pageable);
    }

    public List<EventLogEntry> history(UUID eventId) {
        return repository.findByEventIdOrderByRecordedAtAsc(eventId);
    }
}
