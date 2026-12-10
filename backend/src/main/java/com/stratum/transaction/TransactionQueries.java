package com.stratum.transaction;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.audit.AuditRecorder;
import com.stratum.common.error.ResourceNotFoundException;
import com.stratum.event.outbox.OutboxWriter;
import com.stratum.common.web.PageResponse;
import com.stratum.orchestration.simulated.Catalog;
import com.stratum.orchestration.simulated.Catalog.CustomerSummary;
import com.stratum.transaction.api.TransactionViews;
import com.stratum.transaction.domain.Transaction;
import com.stratum.transaction.domain.TransactionRepository;
import com.stratum.transaction.domain.TransactionStatus;
import com.stratum.transaction.domain.TransactionStep;
import com.stratum.transaction.domain.TransactionType;

/** Read side of the transaction module: filtered listing and detailed inspection. */
@Service
@Transactional(readOnly = true)
public class TransactionQueries {

    public record Filter(Set<TransactionStatus> statuses, TransactionType type, Instant from, Instant to,
                         String query, Boolean hasFailure) {
    }

    private final TransactionRepository transactions;
    private final Catalog catalog;
    private final AuditRecorder audit;
    private final OutboxWriter outbox;
    private final Clock clock;

    TransactionQueries(TransactionRepository transactions, Catalog catalog, AuditRecorder audit, OutboxWriter outbox,
                       Clock clock) {
        this.transactions = transactions;
        this.catalog = catalog;
        this.audit = audit;
        this.outbox = outbox;
        this.clock = clock;
    }

    public PageResponse<TransactionViews.Summary> list(Filter filter, Pageable pageable) {
        Page<Transaction> page = transactions.findAll(toSpecification(filter), pageable);
        List<UUID> ids = page.getContent().stream().map(Transaction::getId).toList();
        Map<UUID, Long> stepCounts = ids.isEmpty() ? Map.of() : transactions.countSteps(ids).stream()
                .collect(Collectors.toMap(TransactionRepository.StepCount::getTransactionId,
                        TransactionRepository.StepCount::getTotal));
        Map<UUID, CustomerSummary> customers = customersOf(page.getContent());
        Instant now = clock.instant();
        return PageResponse.of(page, tx -> new TransactionViews.Summary(
                tx.getId(), tx.getReference(), tx.getType(), tx.getStatus(),
                refOf(customers.get(tx.getCustomerId())), tx.getAmount(), tx.getCurrency(),
                tx.getCreatedAt(), tx.getUpdatedAt(), millis(tx, now), stepCounts.getOrDefault(tx.getId(), 0L),
                failureOf(tx), tx.getScenario()));
    }

    public TransactionViews.Detail detail(UUID id) {
        Transaction tx = transactions.findWithSteps(id)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", id));
        CustomerSummary customer = catalog.customersById(List.of(tx.getCustomerId())).get(tx.getCustomerId());
        Instant now = clock.instant();
        return new TransactionViews.Detail(
                tx.getId(), tx.getReference(), tx.getType(), tx.getStatus(),
                refOf(customer), customer == null ? null : customer.name(), tx.getAmount(), tx.getCurrency(),
                tx.getCorrelationId(), tx.getScenario(), tx.getRequestPayload(),
                tx.getCreatedAt(), tx.getUpdatedAt(), tx.getStartedAt(), tx.getCompletedAt(), millis(tx, now),
                tx.getRecoveryAttempts(), failureOf(tx),
                List.copyOf(tx.getStatus().allowedTargets()),
                tx.getSteps().stream().map(TransactionQueries::toStepView).toList());
    }

    public List<TransactionViews.Step> steps(UUID id) {
        return detail(id).steps();
    }

    /**
     * Merges three sources into one ordered story: audited state changes, step execution and compensation,
     * and events written to the outbox (with their publication status).
     */
    public List<TransactionViews.TimelineEntry> timeline(UUID id) {
        Transaction tx = transactions.findWithSteps(id)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", id));
        List<TransactionViews.TimelineEntry> entries = new ArrayList<>();
        entries.add(new TransactionViews.TimelineEntry(tx.getCreatedAt(), "CREATED", "Transaction created",
                tx.getType() + " for " + tx.getAmount() + " " + tx.getCurrency(), "CREATED"));

        for (var log : audit.historyOf("TRANSACTION", id.toString())) {
            if (!"TRANSACTION_STATE_CHANGED".equals(log.getAction())) {
                continue;
            }
            var d = log.getDetails();
            String to = String.valueOf(d.get("to"));
            String detail = d.containsKey("failureCode")
                    ? d.get("step") + " failed: " + d.get("failureCode")
                    : "from " + d.get("from");
            entries.add(new TransactionViews.TimelineEntry(log.getOccurredAt(), "STATE_CHANGE", "Status → " + to, detail, to));
        }
        for (TransactionStep s : tx.getSteps()) {
            if (s.getStartedAt() != null) {
                entries.add(new TransactionViews.TimelineEntry(s.getStartedAt(), "STEP_STARTED", s.getStepType() + " started",
                        s.getServiceCode() + " service", "RUNNING"));
            }
            if (s.getCompletedAt() != null) {
                String detail = s.getAttempts() + (s.getAttempts() == 1 ? " attempt" : " attempts")
                        + (s.getFailureCode() != null ? " · " + s.getFailureCode() : "");
                entries.add(new TransactionViews.TimelineEntry(s.getCompletedAt(), "STEP_FINISHED",
                        s.getStepType() + (s.getStatus() == com.stratum.transaction.domain.StepStatus.FAILED ? " failed" : " succeeded"),
                        detail, s.getStatus() == com.stratum.transaction.domain.StepStatus.FAILED ? "FAILED" : "SUCCEEDED"));
            }
            if (s.getCompensatedAt() != null) {
                entries.add(new TransactionViews.TimelineEntry(s.getCompensatedAt(), "STEP_COMPENSATED",
                        s.getStepType() + " compensated", s.getCompensationAttempts() + " compensation attempt(s)", "COMPENSATED"));
            }
        }
        for (var event : outbox.eventsFor(id)) {
            entries.add(new TransactionViews.TimelineEntry(event.getCreatedAt(), "EVENT", event.getEventType(),
                    event.getTopic() + " · " + event.getStatus().name().toLowerCase(), event.getStatus().name()));
        }
        entries.sort(java.util.Comparator.comparing(TransactionViews.TimelineEntry::at));
        return entries;
    }

    private Specification<Transaction> toSpecification(Filter f) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (f.statuses() != null && !f.statuses().isEmpty()) {
                predicates.add(root.get("status").in(f.statuses()));
            }
            if (f.type() != null) {
                predicates.add(cb.equal(root.get("type"), f.type()));
            }
            if (f.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), f.from()));
            }
            if (f.to() != null) {
                predicates.add(cb.lessThan(root.get("createdAt"), f.to()));
            }
            if (Boolean.TRUE.equals(f.hasFailure())) {
                predicates.add(cb.isNotNull(root.get("failureCode")));
            } else if (Boolean.FALSE.equals(f.hasFailure())) {
                predicates.add(cb.isNull(root.get("failureCode")));
            }
            if (f.query() != null && !f.query().isBlank()) {
                predicates.add(searchPredicate(f.query().trim(), root, cb));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /** Free-text search: reference prefix, exact correlation id, or customer reference. */
    private Predicate searchPredicate(String q, jakarta.persistence.criteria.Root<Transaction> root,
                                      jakarta.persistence.criteria.CriteriaBuilder cb) {
        List<Predicate> any = new ArrayList<>();
        String escaped = q.toUpperCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        any.add(cb.like(root.get("reference"), escaped + "%", '\\'));
        try {
            any.add(cb.equal(root.get("correlationId"), UUID.fromString(q)));
            any.add(cb.equal(root.get("id"), UUID.fromString(q)));
        } catch (IllegalArgumentException notAUuid) {
            // only reference and customer search apply
        }
        catalog.customerByRef(q.toUpperCase()).ifPresent(c -> any.add(cb.equal(root.get("customerId"), c.id())));
        return cb.or(any.toArray(Predicate[]::new));
    }

    private Map<UUID, CustomerSummary> customersOf(Collection<Transaction> txs) {
        Set<UUID> ids = txs.stream().map(Transaction::getCustomerId).collect(Collectors.toSet());
        return ids.isEmpty() ? Map.of() : catalog.customersById(ids);
    }

    private static TransactionViews.Step toStepView(TransactionStep s) {
        Long duration = s.getStartedAt() != null && s.getCompletedAt() != null
                ? s.getCompletedAt().toEpochMilli() - s.getStartedAt().toEpochMilli() : null;
        return new TransactionViews.Step(s.getSequence(), s.getStepType(), s.getServiceCode(), s.getStatus(),
                s.isCompensable(), s.getAttempts(), s.getStartedAt(), s.getCompletedAt(), duration,
                s.getFailureCode() == null ? null
                        : new TransactionViews.Failure(s.getFailureCode(), s.getFailureClass(), s.getFailureMessage()),
                s.getCompensationAttempts(), s.getCompensatedAt(), s.getOutput());
    }

    private static TransactionViews.Failure failureOf(Transaction tx) {
        return tx.getFailureCode() == null ? null
                : new TransactionViews.Failure(tx.getFailureCode(), tx.getFailureClass(), tx.getFailureMessage());
    }

    private static Long millis(Transaction tx, Instant now) {
        var d = tx.duration(now);
        return d == null ? null : d.toMillis();
    }

    private static String refOf(CustomerSummary c) {
        return c == null ? null : c.externalRef();
    }
}
