package com.stratum.orchestration.simulated;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface PaymentAuthorizationRepository extends JpaRepository<PaymentAuthorization, UUID> {

    Optional<PaymentAuthorization> findByTransactionId(UUID transactionId);
}
