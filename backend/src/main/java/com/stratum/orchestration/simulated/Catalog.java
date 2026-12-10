package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only view of the simulated Customer Service and product catalogue, used by other modules
 * (transaction creation, explorer search). Returns immutable records, never entities.
 */
@Service
public class Catalog {

    public static final String CURRENCY = "USD";

    public record CustomerSummary(UUID id, String externalRef, String name) {
    }

    public record ProductSummary(UUID id, String sku, String name, BigDecimal unitPrice, boolean digital) {
    }

    private final CustomerRepository customers;
    private final ProductRepository products;

    Catalog(CustomerRepository customers, ProductRepository products) {
        this.customers = customers;
        this.products = products;
    }

    @Transactional(readOnly = true)
    public Optional<CustomerSummary> customerByRef(String externalRef) {
        return customers.findByExternalRef(externalRef).map(Catalog::toSummary);
    }

    @Transactional(readOnly = true)
    public Map<UUID, CustomerSummary> customersById(Collection<UUID> ids) {
        return customers.findByIdIn(ids).stream()
                .collect(Collectors.toMap(Customer::getId, Catalog::toSummary));
    }

    /** Products keyed by SKU; SKUs that do not exist are simply absent from the map. */
    @Transactional(readOnly = true)
    public Map<String, ProductSummary> productsBySku(Collection<String> skus) {
        return products.findBySkuIn(skus).stream()
                .map(p -> new ProductSummary(p.getId(), p.getSku(), p.getName(), p.getUnitPrice(), p.isDigital()))
                .collect(Collectors.toMap(ProductSummary::sku, Function.identity()));
    }

    private static CustomerSummary toSummary(Customer c) {
        return new CustomerSummary(c.getId(), c.getExternalRef(), c.getName());
    }
}
