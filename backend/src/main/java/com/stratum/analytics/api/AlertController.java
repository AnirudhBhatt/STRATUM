package com.stratum.analytics.api;

import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.analytics.Alerts;
import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.common.web.PageResponse;

@RestController
@Validated
@RequestMapping("/api/v1/alerts")
class AlertController {

    record StatusChange(@NotNull Alerts.Status status, @Size(max = 1000) String note, Long version) {
    }

    private final Alerts alerts;

    AlertController(Alerts alerts) {
        this.alerts = alerts;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('ALERT_READ')")
    PageResponse<Alerts.Alert> list(@RequestParam(required = false) Set<Alerts.Status> status,
                                    @RequestParam(required = false) Severity severity,
                                    @RequestParam(required = false) Category category,
                                    @RequestParam(required = false) String serviceCode,
                                    @RequestParam(defaultValue = "0") @Min(0) int page,
                                    @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        var statuses = status == null ? null : status.stream().map(Enum::name).collect(java.util.stream.Collectors.toSet());
        return alerts.search(new Alerts.Filter(statuses, severity == null ? null : severity.name(),
                category == null ? null : category.name(), serviceCode), page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ALERT_READ')")
    Alerts.Detail detail(@PathVariable UUID id) {
        return alerts.detail(id);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAuthority('ALERT_MANAGE')")
    Alerts.Detail changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange change,
                               @AuthenticationPrincipal AuthenticatedUser user) {
        return alerts.changeStatus(id, change.status(), change.note(), user.id(), change.version());
    }

    enum Severity { CRITICAL, HIGH, MEDIUM, LOW }

    enum Category { TRANSACTIONS, LATENCY, RETRIES, EVENTS, SERVICE_HEALTH, RECOVERY }
}
