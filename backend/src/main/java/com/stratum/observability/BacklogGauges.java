package com.stratum.observability;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Backlog gauges read from PostgreSQL every 15 s, not on each scrape, so a scrape never runs queries:
 * <ul>
 *   <li>{@code stratum.outbox.backlog{status=pending|failed}}</li>
 *   <li>{@code stratum.deadletters.open}</li>
 *   <li>{@code stratum.transactions.current{status}} for the non-final states</li>
 * </ul>
 * Values are the database's counts at the last refresh, shared by every instance.
 */
@Component
class BacklogGauges {

    private static final Logger log = LoggerFactory.getLogger(BacklogGauges.class);
    private static final String[] OPEN_STATUSES = {"CREATED", "VALIDATING", "PROCESSING", "COMPENSATING", "PENDING_RECOVERY"};

    private final JdbcTemplate jdbc;
    private final AtomicLong outboxPending = new AtomicLong();
    private final AtomicLong outboxFailed = new AtomicLong();
    private final AtomicLong deadLetters = new AtomicLong();
    private final Map<String, AtomicLong> transactions = new ConcurrentHashMap<>();

    BacklogGauges(JdbcTemplate jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        Gauge.builder("stratum.outbox.backlog", outboxPending, AtomicLong::get).tag("status", "pending")
                .description("Outbox rows not yet published").register(registry);
        Gauge.builder("stratum.outbox.backlog", outboxFailed, AtomicLong::get).tag("status", "failed")
                .description("Outbox rows that exhausted their publish attempts").register(registry);
        Gauge.builder("stratum.deadletters.open", deadLetters, AtomicLong::get)
                .description("Dead-lettered events awaiting replay or discard").register(registry);
        for (String status : OPEN_STATUSES) {
            AtomicLong value = new AtomicLong();
            transactions.put(status, value);
            Gauge.builder("stratum.transactions.current", value, AtomicLong::get).tag("status", status)
                    .description("Transactions currently in a non-final state").register(registry);
        }
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 5_000)
    void refresh() {
        try {
            jdbc.query("select status, count(*) from outbox_events where status in ('PENDING', 'FAILED') group by status", rs -> {
                outboxPending.set(0);
                outboxFailed.set(0);
                while (rs.next()) {
                    ("PENDING".equals(rs.getString(1)) ? outboxPending : outboxFailed).set(rs.getLong(2));
                }
                return null;
            });
            deadLetters.set(jdbc.queryForObject("select count(*) from dead_letter_events where status = 'OPEN'", Long.class));
            transactions.values().forEach(v -> v.set(0));
            jdbc.query("select status, count(*) from transactions where status in ('CREATED', 'VALIDATING', 'PROCESSING', "
                    + "'COMPENSATING', 'PENDING_RECOVERY') group by status", rs -> {
                transactions.get(rs.getString(1)).set(rs.getLong(2));
            });
        } catch (RuntimeException e) {
            log.warn("Backlog gauges not refreshed: {}", e.getMessage());
        }
    }
}
