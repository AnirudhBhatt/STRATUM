package com.stratum.orchestration.simulated;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface ProductRepository extends JpaRepository<Product, UUID> {

    List<Product> findBySkuIn(Collection<String> skus);
}
