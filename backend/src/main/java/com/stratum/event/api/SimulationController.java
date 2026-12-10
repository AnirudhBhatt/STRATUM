package com.stratum.event.api;

import java.util.Map;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.event.outbox.Redelivery;

/** Demo harness, Administrator only. Not registered at all unless {@code stratum.demo.simulation-enabled} is true. */
@RestController
@RequestMapping("/api/v1/admin/simulation")
@ConditionalOnProperty(name = "stratum.demo.simulation-enabled", havingValue = "true")
class SimulationController {

    private final Redelivery redelivery;

    SimulationController(Redelivery redelivery) {
        this.redelivery = redelivery;
    }

    @PostMapping("/redeliver/{eventId}")
    @PreAuthorize("hasAuthority('USER_MANAGE')")
    ResponseEntity<Map<String, Object>> redeliver(@PathVariable UUID eventId, @AuthenticationPrincipal AuthenticatedUser user) {
        UUID outboxId = redelivery.redeliver(eventId, user.id());
        return ResponseEntity.accepted().body(Map.of("eventId", eventId, "outboxId", outboxId, "simulated", true));
    }
}
