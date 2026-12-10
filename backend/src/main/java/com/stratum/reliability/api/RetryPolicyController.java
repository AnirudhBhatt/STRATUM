package com.stratum.reliability.api;

import java.time.Duration;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.reliability.RetryPolicies;
import com.stratum.reliability.RetryPolicy;

/** Retry settings per service. A change applies to the next call, with no restart. */
@RestController
@RequestMapping("/api/v1/admin/retry-policies")
class RetryPolicyController {

    record PolicyView(String serviceCode, int maxAttempts, long initialBackoffMs, double backoffMultiplier,
                      long maxBackoffMs, long timeoutMs) {

        static PolicyView of(RetryPolicy p) {
            return new PolicyView(p.serviceCode(), p.maxAttempts(), p.initialBackoff().toMillis(), p.multiplier(),
                    p.maxBackoff().toMillis(), p.timeout().toMillis());
        }
    }

    record PolicyUpdate(@NotNull @Min(1) @Max(10) Integer maxAttempts,
                        @NotNull @Min(10) @Max(60_000) Integer initialBackoffMs,
                        @NotNull @DecimalMin("1.0") @DecimalMax("10.0") Double backoffMultiplier,
                        @NotNull @Min(10) @Max(300_000) Integer maxBackoffMs,
                        @NotNull @Min(50) @Max(60_000) Integer timeoutMs) {
    }

    private final RetryPolicies policies;

    RetryPolicyController(RetryPolicies policies) {
        this.policies = policies;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SERVICE_READ')")
    List<PolicyView> list() {
        return policies.list().stream().map(PolicyView::of).toList();
    }

    @PutMapping("/{serviceCode}")
    @PreAuthorize("hasAuthority('SERVICE_CONFIGURE')")
    PolicyView update(@PathVariable String serviceCode, @Valid @RequestBody PolicyUpdate body,
                      @AuthenticationPrincipal AuthenticatedUser user) {
        return PolicyView.of(policies.update(new RetryPolicy(serviceCode, body.maxAttempts(),
                Duration.ofMillis(body.initialBackoffMs()), body.backoffMultiplier(), Duration.ofMillis(body.maxBackoffMs()),
                Duration.ofMillis(body.timeoutMs())), user.id()));
    }
}
