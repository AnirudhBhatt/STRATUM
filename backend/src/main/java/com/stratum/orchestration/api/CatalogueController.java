package com.stratum.orchestration.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.orchestration.simulated.Catalogue;

@RestController
class CatalogueController {

    private final Catalogue catalogue;

    CatalogueController(Catalogue catalogue) {
        this.catalogue = catalogue;
    }

    /** Synthetic customers and products (with available stock), for the new-transaction form. */
    @GetMapping("/api/v1/catalogue")
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    Catalogue.View catalogue() {
        return catalogue.view();
    }
}
