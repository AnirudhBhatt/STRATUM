package com.stratum.transaction.api;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.stratum.transaction.domain.Scenario;
import com.stratum.transaction.domain.TransactionType;

/**
 * Request to start a business transaction. The amount is deliberately absent: it is computed from
 * catalogue prices on the server, so a client can never choose what it pays.
 */
public record CreateTransactionRequest(
        @NotNull TransactionType type,
        @NotBlank @Pattern(regexp = "CUS-\\d{5}", message = "must look like CUS-10001") String customerRef,
        @NotNull @Size(min = 1, max = 20) List<@Valid @NotNull Item> items,
        @NotNull @Valid Payment payment,
        Scenario scenario) {

    public record Item(
            @NotBlank @Size(max = 40) String sku,
            @Min(1) @Max(100) int quantity) {
    }

    public record Payment(
            @NotBlank @Pattern(regexp = "tok_sim_[a-z0-9_]{2,40}", message = "must be a simulated token such as tok_sim_visa")
            String tokenRef) {
    }
}
