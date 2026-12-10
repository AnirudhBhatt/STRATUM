package com.stratum.event.outbox;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Retention for event bookkeeping. Published outbox rows are only history once Kafka has them. Processed-event
 * markers are kept longer than Kafka's topic retention, so no redelivery can outlive the marker that de-duplicates it.
 */
@Component
class OutboxMaintenance {

    private static final Logger log = LoggerFactory.getLogger(OutboxMaintenance.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Duration publishedRetention;
    private final Duration markerRetention;

    OutboxMaintenance(JdbcTemplate jdbc, Clock clock,
                      @Value("${stratum.outbox.retention.published}") Duration publishedRetention,
                      @Value("${stratum.outbox.retention.processed-markers}") Duration markerRetention) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.publishedRetention = publishedRetention;
        this.markerRetention = markerRetention;
    }

    @Scheduled(cron = "0 15 3 * * *", zone = "UTC")
    void purge() {
        var now = clock.instant();
        int outbox = jdbc.update("delete from outbox_events where status = 'PUBLISHED' and published_at < ?",
                Timestamp.from(now.minus(publishedRetention)));
        int markers = jdbc.update("delete from processed_events where processed_at < ?",
                Timestamp.from(now.minus(markerRetention)));
        log.info("Retention: removed {} published outbox rows and {} processed-event markers", outbox, markers);
    }
}
