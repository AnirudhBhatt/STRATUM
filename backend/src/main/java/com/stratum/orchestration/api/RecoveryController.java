package com.stratum.orchestration.api;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.api.AuthenticatedUser;
import com.stratum.orchestration.RecoveryService;
import com.stratum.reliability.RecoveryAttempts;

/** Operator recovery of parked transactions. The work continues asynchronously; the response is 202. */
@RestController
@RequestMapping("/api/v1/transactions/{id}")
class RecoveryController {

    enum RecoverAction { RESUME, COMPENSATE }

    record RecoverRequest(@NotNull RecoverAction action, @NotBlank @Size(max = 500) String reason) {
    }

    private final RecoveryService recovery;
    private final RecoveryAttempts attempts;

    RecoveryController(RecoveryService recovery, RecoveryAttempts attempts) {
        this.recovery = recovery;
        this.attempts = attempts;
    }

    @PostMapping("/retry")
    @PreAuthorize("hasAuthority('TRANSACTION_RECOVER')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RecoveryService.Accepted retry(@PathVariable UUID id, @AuthenticationPrincipal AuthenticatedUser user) {
        return recovery.retry(id, user.id());
    }

    @PostMapping("/recover")
    @PreAuthorize("hasAuthority('TRANSACTION_RECOVER')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RecoveryService.Accepted recover(@PathVariable UUID id, @Valid @RequestBody RecoverRequest request,
                                     @AuthenticationPrincipal AuthenticatedUser user) {
        return recovery.recover(id, RecoveryAttempts.Action.valueOf(request.action().name()), request.reason(), user.id());
    }

    @GetMapping("/recovery-attempts")
    @PreAuthorize("hasAuthority('TRANSACTION_READ')")
    List<RecoveryAttempts.Attempt> history(@PathVariable UUID id) {
        return attempts.history(id);
    }
}
