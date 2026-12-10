package com.stratum.event.consume;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface DeadLetterRepository extends JpaRepository<DeadLetterEvent, UUID> {

    Page<DeadLetterEvent> findByStatus(DeadLetterEvent.Status status, Pageable pageable);
}
