package com.stratum.common;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Background jobs: outbox relay, retention cleanup, and (Phase 5) stall detection and health snapshots. */
@Configuration
@EnableScheduling
class SchedulingConfig {
}
