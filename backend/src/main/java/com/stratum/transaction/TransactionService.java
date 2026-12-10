package com.stratum.transaction;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stratum.audit.AuditRecorder;
import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;
import com.stratum.common.web.CorrelationIdFilter;
import com.stratum.event.EventType;
import com.stratum.event.outbox.OutboxWriter;
import com.stratum.orchestration.simulated.Catalog;
import com.stratum.orchestration.simulated.Catalog.ProductSummary;
import com.stratum.transaction.api.CreateTransactionRequest;
import com.stratum.transaction.domain.IdempotencyRecord;
import com.stratum.transaction.domain.IdempotencyRecordRepository;
import com.stratum.transaction.domain.Transaction;
import com.stratum.transaction.domain.TransactionRepository;

/**
 * Starts business transactions exactly once per idempotency key.
 *
 * <p>Correctness under concurrency comes from the database: the unique constraint on
 * (user_id, idempotency_key) lets exactly one request commit. A concurrent duplicate blocks on that index
 * until the winner commits, then fails, rolls back everything it wrote, and replays the winner's result.
 * The fast-path lookup only avoids wasted work for sequential retries; it is not what guarantees safety.
 */
@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);
    static final String IDEMPOTENCY_CONSTRAINT = "ux_idempotency_user_key";

    public record CreationOutcome(UUID transactionId, boolean replayed) {
    }

    private final TransactionRepository transactions;
    private final IdempotencyRecordRepository idempotencyRecords;
    private final Catalog catalog;
    private final OutboxWriter outbox;
    private final AuditRecorder audit;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final Clock clock;
    private final Duration idempotencyRetention;
    private final ApplicationEventPublisher events;
    private final TransactionMetrics metrics;

    TransactionService(TransactionRepository transactions, IdempotencyRecordRepository idempotencyRecords,
                       Catalog catalog, OutboxWriter outbox, AuditRecorder audit, ObjectMapper objectMapper,
                       PlatformTransactionManager txManager, Clock clock,
                       @Value("${stratum.idempotency.retention}") Duration idempotencyRetention,
                       ApplicationEventPublisher events, TransactionMetrics metrics) {
        this.metrics = metrics;
        this.transactions = transactions;
        this.idempotencyRecords = idempotencyRecords;
        this.catalog = catalog;
        this.outbox = outbox;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.writeTx = new TransactionTemplate(txManager);
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        this.clock = clock;
        this.idempotencyRetention = idempotencyRetention;
        this.events = events;
    }

    public CreationOutcome create(CreateTransactionRequest request, String idempotencyKey, AuthenticatedUser user) {
        if (request.scenario() != null && !user.hasPermission("SIMULATION_SCENARIO")) {
            throw new AccessDeniedException("SIMULATION_SCENARIO required");
        }
        String requestHash = hash(request);

        var existing = readTx.execute(s -> idempotencyRecords.findByUserIdAndIdempotencyKey(user.id(), idempotencyKey));
        if (existing != null && existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            UUID id = writeTx.execute(s -> createNew(request, idempotencyKey, requestHash, user));
            return new CreationOutcome(id, false);
        } catch (DataIntegrityViolationException e) {
            if (!violates(e, IDEMPOTENCY_CONSTRAINT)) {
                throw e;
            }
            log.debug("Concurrent duplicate for idempotency key {}; replaying the committed result", idempotencyKey);
            IdempotencyRecord winner = readTx.execute(s -> idempotencyRecords
                    .findByUserIdAndIdempotencyKey(user.id(), idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException("Idempotency winner vanished", e)));
            return replay(winner, requestHash);
        }
    }

    private UUID createNew(CreateTransactionRequest request, String idempotencyKey, String requestHash,
                           AuthenticatedUser user) {
        var customer = catalog.customerByRef(request.customerRef())
                .orElseThrow(() -> new StratumException(ErrorCode.UNKNOWN_CUSTOMER,
                        "No customer with reference " + request.customerRef()));
        Map<String, ProductSummary> products = resolveProducts(request);
        BigDecimal amount = request.items().stream()
                .map(i -> products.get(i.sku()).unitPrice().multiply(BigDecimal.valueOf(i.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        var now = clock.instant();
        var tx = Transaction.create(request.type(), customer.id(), amount, Catalog.CURRENCY,
                CorrelationIdFilter.current(), user.id(), request.scenario(), normalizedPayload(request, products), now);
        transactions.save(tx);
        // Flush first: the idempotency row references the transaction by plain id, so Hibernate cannot order
        // the inserts for us, and the foreign key is checked immediately.
        transactions.flush();

        metrics.created(tx.getType());
        outbox.append(EventType.TRANSACTION_CREATED, tx.getId(), tx.getCorrelationId(), new TransactionCreatedEvent(
                tx.getReference(), tx.getType().name(), customer.id(), amount, Catalog.CURRENCY,
                request.items().size(), request.scenario() == null ? null : request.scenario().name()));
        audit.record(user.id(), "TRANSACTION_CREATED", "TRANSACTION", tx.getId().toString(), Map.of(
                "reference", tx.getReference(),
                "type", tx.getType().name(),
                "amount", amount,
                "scenario", request.scenario() == null ? "NONE" : request.scenario().name()));

        idempotencyRecords.saveAndFlush(new IdempotencyRecord(user.id(), idempotencyKey, requestHash, tx.getId(),
                202, now, now.plus(idempotencyRetention)));
        events.publishEvent(new TransactionCreated(tx.getId()));   // delivered only if this transaction commits
        return tx.getId();
    }

    private Map<String, ProductSummary> resolveProducts(CreateTransactionRequest request) {
        var skus = request.items().stream().map(CreateTransactionRequest.Item::sku).toList();
        if (new HashSet<>(skus).size() != skus.size()) {
            throw new StratumException(ErrorCode.UNSUPPORTED_ITEMS, "Each SKU may appear only once; combine quantities");
        }
        Map<String, ProductSummary> products = catalog.productsBySku(skus);
        List<String> unknown = skus.stream().filter(sku -> !products.containsKey(sku)).toList();
        if (!unknown.isEmpty()) {
            throw new StratumException(ErrorCode.UNKNOWN_PRODUCT, "Unknown SKU(s): " + String.join(", ", unknown));
        }
        if (request.type().requiresDigitalItems()) {
            List<String> physical = products.values().stream().filter(p -> !p.digital()).map(ProductSummary::sku).toList();
            if (!physical.isEmpty()) {
                throw new StratumException(ErrorCode.UNSUPPORTED_ITEMS,
                        "DIGITAL_ORDER accepts digital products only; physical: " + String.join(", ", physical));
            }
        }
        return products;
    }

    /** The validated request with server-side prices, kept on the transaction for inspection and replay. */
    private JsonNode normalizedPayload(CreateTransactionRequest request, Map<String, ProductSummary> products) {
        var root = objectMapper.createObjectNode();
        var items = root.putArray("items");
        for (var item : request.items()) {
            var product = products.get(item.sku());
            items.addObject()
                    .put("sku", item.sku())
                    .put("name", product.name())
                    .put("quantity", item.quantity())
                    .put("unitPrice", product.unitPrice());
        }
        root.putObject("payment").put("tokenRef", request.payment().tokenRef());
        return root;
    }

    private CreationOutcome replay(IdempotencyRecord record, String requestHash) {
        if (!record.matches(requestHash)) {
            throw new StratumException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "Idempotency key '" + record.getIdempotencyKey() + "' was already used for a different request");
        }
        return new CreationOutcome(record.getTransactionId(), true);
    }

    private String hash(CreateTransactionRequest request) {
        try {
            byte[] canonical = objectMapper.writeValueAsString(request).getBytes(StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot hash request", e);
        }
    }

    private static boolean violates(DataIntegrityViolationException e, String constraint) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve && constraint.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
        }
        return false;
    }
}
