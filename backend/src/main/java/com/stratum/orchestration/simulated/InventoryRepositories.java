package com.stratum.orchestration.simulated;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface InventoryItemRepository extends JpaRepository<InventoryItem, UUID> {

    /**
     * SELECT … FOR UPDATE, always in product-id order. Locking rows in one global order means two transactions
     * reserving overlapping products queue behind each other instead of deadlocking.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InventoryItem i where i.productId in :productIds order by i.productId")
    List<InventoryItem> lockAll(Collection<UUID> productIds);
}

interface InventoryReservationRepository extends JpaRepository<InventoryReservation, UUID> {

    List<InventoryReservation> findByTransactionId(UUID transactionId);
}
