package com.stratum.event.consume;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

interface EventLogRepository extends JpaRepository<EventLogEntry, UUID>, JpaSpecificationExecutor<EventLogEntry> {

    List<EventLogEntry> findByEventIdOrderByRecordedAtAsc(UUID eventId);
}
