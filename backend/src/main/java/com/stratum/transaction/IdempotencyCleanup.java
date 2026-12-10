package com.stratum.transaction;

import java.sql.Timestamp;
import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes expired idempotency keys; after expiry a key may be reused for a new transaction. */
@Component
class IdempotencyCleanup {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanup.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    IdempotencyCleanup(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(cron = "0 45 3 * * *", zone = "UTC")
    void purgeExpired() {
        int removed = jdbc.update("delete from idempotency_records where expires_at < ?", Timestamp.from(clock.instant()));
        log.info("Removed {} expired idempotency records", removed);
    }
}
