package com.stratum.orchestration.simulated;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface CustomerRepository extends JpaRepository<Customer, UUID> {

    Optional<Customer> findByExternalRef(String externalRef);

    List<Customer> findByIdIn(java.util.Collection<UUID> ids);
}
