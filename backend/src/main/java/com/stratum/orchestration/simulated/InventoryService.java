package com.stratum.orchestration.simulated;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.transaction.domain.Scenario;

/**
 * Simulated Inventory Service. Stock is a hot, contended resource, so reservations take pessimistic row locks
 * (in a fixed order) and the schema's CHECK (reserved &lt;= on_hand) backs the Java check.
 */
@Service
public class InventoryService {

    static final String SERVICE = "INVENTORY";
    /** TRANSIENT_INVENTORY_OUTAGE fails this many attempts before the service "recovers". */
    static final int OUTAGE_FAILED_ATTEMPTS = 2;

    public record Line(String sku, UUID productId, int quantity) {
    }

    private final InventoryItemRepository items;
    private final InventoryReservationRepository reservations;
    private final Clock clock;

    InventoryService(InventoryItemRepository items, InventoryReservationRepository reservations, Clock clock) {
        this.items = items;
        this.reservations = reservations;
        this.clock = clock;
    }

    @Transactional
    public List<UUID> reserve(UUID transactionId, List<Line> lines, Scenario scenario, int attempt) {
        if (scenario == Scenario.TRANSIENT_INVENTORY_OUTAGE && attempt <= OUTAGE_FAILED_ATTEMPTS) {
            throw new TransientServiceException(SERVICE, "INVENTORY_UNAVAILABLE",
                    "Simulated inventory outage (attempt " + attempt + ")");
        }
        if (scenario == Scenario.INVENTORY_FAILURE || scenario == Scenario.COMPENSATION_FAILURE) {
            throw new PermanentServiceException(SERVICE, "INSUFFICIENT_STOCK", "Simulated stock shortage");
        }
        var existing = reservations.findByTransactionId(transactionId);
        if (!existing.isEmpty()) {
            return existing.stream().map(InventoryReservation::getId).toList();
        }

        Map<UUID, InventoryItem> locked = items.lockAll(lines.stream().map(Line::productId).toList()).stream()
                .collect(Collectors.toMap(InventoryItem::getProductId, Function.identity()));
        List<String> shortSkus = lines.stream()
                .filter(l -> !locked.containsKey(l.productId()) || locked.get(l.productId()).available() < l.quantity())
                .map(Line::sku)
                .toList();
        if (!shortSkus.isEmpty()) {
            throw new PermanentServiceException(SERVICE, "INSUFFICIENT_STOCK", "Not enough stock for " + String.join(", ", shortSkus));
        }

        Instant now = clock.instant();
        List<UUID> ids = new ArrayList<>();
        for (Line line : lines) {
            locked.get(line.productId()).reserve(line.quantity(), now);
            ids.add(reservations.save(new InventoryReservation(transactionId, line.productId(), line.quantity(), now)).getId());
        }
        return ids;
    }

    @Transactional
    public void release(UUID transactionId) {
        var active = reservations.findByTransactionId(transactionId).stream()
                .filter(r -> r.getStatus() == InventoryReservation.Status.RESERVED)
                .toList();
        if (active.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        Map<UUID, InventoryItem> locked = items.lockAll(active.stream().map(InventoryReservation::getProductId).toList())
                .stream().collect(Collectors.toMap(InventoryItem::getProductId, Function.identity()));
        for (InventoryReservation reservation : active) {
            locked.get(reservation.getProductId()).release(reservation.getQuantity(), now);
            reservation.release(now);
        }
    }
}
