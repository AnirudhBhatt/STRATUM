package com.stratum.event.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Publishes committed outbox rows to Kafka.
 *
 * <p>One relay is active at a time across all instances (a transaction-scoped PostgreSQL advisory lock); the
 * others skip the round. That is what makes per-transaction ordering hold: a later event of a transaction is
 * never published while an earlier one is waiting for a retry. {@code FOR UPDATE SKIP LOCKED} keeps the relay
 * from blocking on rows that another session (for example the retention job) has locked.
 *
 * <p>A row is marked PUBLISHED only after the broker acknowledged it. If the relay dies between the ack and the
 * commit, the row is published again later: delivery is at-least-once and consumers de-duplicate by eventId.
 */
@Component
@ConditionalOnProperty(name = "stratum.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long RELAY_LOCK_KEY = 0x5354_5241_5455_4DL;   // "STRATUM"
    private static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(60);

    private record PendingRow(UUID id, UUID aggregateId, String topic, String key, String payload, String headers, int attempts,
                              Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Clock clock;
    private final int batchSize;
    private final int maxAttempts;
    private final OutboxTraceContext traceContext;
    private final Timer lag;

    OutboxRelay(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka, PlatformTransactionManager txManager,
                ObjectMapper json, Clock clock, OutboxTraceContext traceContext, MeterRegistry meters,
                @Value("${stratum.outbox.relay.batch-size}") int batchSize,
                @Value("${stratum.outbox.relay.max-attempts}") int maxAttempts) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = new TransactionTemplate(txManager);
        this.json = json;
        this.clock = clock;
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
        this.traceContext = traceContext;
        this.lag = Timer.builder("stratum.outbox.lag")
                .description("Time from an outbox row being written to the broker acknowledging it")
                .publishPercentileHistogram().register(meters);
    }

    @Scheduled(fixedDelayString = "${stratum.outbox.relay.interval-ms}")
    void relay() {
        int published;
        do {
            published = relayBatch();
        } while (published == batchSize);   // drain a backlog without waiting for the next tick
    }

    /**
     * Publishes one batch; returns how many rows were published.
     *
     * <p>Every send of the batch is started before any acknowledgement is awaited, so the relay pays roughly one
     * broker round trip per batch instead of one per event (a synchronous send per row capped the relay well below
     * the load target). The events of one transaction share a message key and so a partition, and the idempotent
     * producer keeps their order there. Events of the same transaction are chained, so a later one is sent only after the
     * earlier one was acknowledged: after the first failure of a transaction its later events in the batch are not
     * sent, stay PENDING, and are claimed again only after the failed one has gone out.
     */
    public int relayBatch() {
        Integer published = tx.execute(status -> {
            Boolean leader = jdbc.queryForObject("select pg_try_advisory_xact_lock(?)", Boolean.class, RELAY_LOCK_KEY);
            if (!Boolean.TRUE.equals(leader)) {
                return 0;
            }
            List<PendingRow> rows = claim();
            List<CompletableFuture<?>> sends = new ArrayList<>(rows.size());
            Map<UUID, CompletableFuture<?>> lastOfAggregate = new HashMap<>();
            for (PendingRow row : rows) {
                CompletableFuture<?> earlier = lastOfAggregate.get(row.aggregateId());
                // A later event of the same transaction is sent only once the earlier one is acknowledged (and not
                // at all if it failed); the send is moved off the producer's callback thread.
                CompletableFuture<?> sent = earlier == null ? send(row) : earlier.thenComposeAsync(ack -> send(row));
                lastOfAggregate.put(row.aggregateId(), sent);
                sends.add(sent);
            }
            long deadline = System.nanoTime() + SEND_TIMEOUT.toNanos();
            List<Object[]> acknowledged = new ArrayList<>(rows.size());
            Set<UUID> blockedAggregates = new HashSet<>();
            for (int i = 0; i < rows.size(); i++) {
                PendingRow row = rows.get(i);
                try {
                    await(sends.get(i), deadline);
                    Instant now = clock.instant();
                    acknowledged.add(new Object[] {Timestamp.from(now), row.id()});
                    lag.record(Duration.between(row.createdAt(), now));
                } catch (Exception e) {
                    if (blockedAggregates.add(row.aggregateId())) {
                        recordFailure(row, e);
                    }
                }
            }
            if (!acknowledged.isEmpty()) {
                jdbc.batchUpdate("update outbox_events set status = 'PUBLISHED', published_at = ?, attempts = attempts + 1, "
                        + "last_error = null where id = ?", acknowledged);
            }
            return acknowledged.size();
        });
        return published == null ? 0 : published;
    }

    private List<PendingRow> claim() {
        return jdbc.query("""
                        select o.id, o.aggregate_id, o.topic, o.message_key, o.payload::text, o.headers::text, o.attempts, o.created_at
                        from outbox_events o
                        where o.status = 'PENDING' and o.next_attempt_at <= ?
                          and not exists (
                              select 1 from outbox_events e
                              where e.aggregate_id = o.aggregate_id and e.created_at < o.created_at
                                and (e.status = 'FAILED' or (e.status = 'PENDING' and e.next_attempt_at > ?)))
                        order by o.created_at, o.id
                        limit ?
                        for update of o skip locked""",
                (rs, i) -> new PendingRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7),
                        rs.getTimestamp(8).toInstant()),
                Timestamp.from(clock.instant()), Timestamp.from(clock.instant()), batchSize);
    }

    /** Starts the send; a failure to even start it comes back as a failed future. */
    private CompletableFuture<?> send(PendingRow row) {
        try {
            var record = new ProducerRecord<String, String>(row.topic(), row.key(), row.payload());
            Map<String, String> headers = json.readValue(row.headers(), new TypeReference<>() { });
            headers.forEach((name, value) -> {
                if (!OutboxTraceContext.TRACE_HEADERS.contains(name)) {
                    record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
                }
            });
            return traceContext.continueTrace(headers, "outbox publish " + row.topic(), () -> kafka.send(record));
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static void await(CompletableFuture<?> send, long deadlineNanos) throws Exception {
        try {
            send.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        } catch (TimeoutException e) {
            throw new TimeoutException("Broker did not acknowledge within " + SEND_TIMEOUT.toSeconds() + " s");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private void recordFailure(PendingRow row, Exception e) {
        int attempts = row.attempts() + 1;
        boolean giveUp = attempts >= maxAttempts;
        Instant next = clock.instant().plus(backoff(attempts));
        String error = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
        jdbc.update("update outbox_events set attempts = ?, next_attempt_at = ?, last_error = ?, status = ? where id = ?",
                attempts, Timestamp.from(next), error.length() > 1000 ? error.substring(0, 1000) : error,
                giveUp ? "FAILED" : "PENDING", row.id());
        if (giveUp) {
            log.error("Outbox event {} to {} FAILED after {} attempts: {}", row.id(), row.topic(), attempts, error);
        } else {
            log.warn("Outbox event {} to {} failed (attempt {}), next try at {}: {}", row.id(), row.topic(), attempts, next, error);
        }
    }

    /** 1 s, 2 s, 4 s … capped at 60 s. */
    static Duration backoff(int attempts) {
        long millis = 500L * (1L << Math.min(attempts, 16));
        return Duration.ofMillis(Math.min(millis, MAX_BACKOFF.toMillis()));
    }
}
