package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Simulated Customer Service: confirms the customer may place an order of this size. */
@Service
public class CustomerService {

    static final String SERVICE = "CUSTOMER";

    public record Validation(String customerRef, String status, BigDecimal creditLimit, String email) {
    }

    private final CustomerRepository customers;

    CustomerService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Transactional(readOnly = true)
    public Validation validate(UUID customerId, BigDecimal amount) {
        Customer customer = customers.findById(customerId)
                .orElseThrow(() -> new PermanentServiceException(SERVICE, "CUSTOMER_NOT_FOUND", "Customer does not exist"));
        if (customer.getStatus() != Customer.Status.ACTIVE) {
            throw new PermanentServiceException(SERVICE, "CUSTOMER_" + customer.getStatus(),
                    "Customer " + customer.getExternalRef() + " is " + customer.getStatus().name().toLowerCase());
        }
        if (customer.getCreditLimit().compareTo(amount) < 0) {
            throw new PermanentServiceException(SERVICE, "CREDIT_LIMIT_EXCEEDED",
                    "Order total " + amount + " exceeds credit limit " + customer.getCreditLimit());
        }
        return new Validation(customer.getExternalRef(), customer.getStatus().name(), customer.getCreditLimit(),
                customer.getEmail());
    }
}
