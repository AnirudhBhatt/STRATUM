package com.stratum.orchestration.simulated;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByTransactionId(UUID transactionId);
}
