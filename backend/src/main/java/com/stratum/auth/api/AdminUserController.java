package com.stratum.auth.api;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.stratum.auth.UserAdministration;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasAuthority('USER_MANAGE')")
class AdminUserController {

    record CreateUser(@NotBlank @Email @Size(max = 254) String email,
                      @NotBlank @Size(max = 120) String displayName,
                      @NotBlank @Size(min = 12, max = 200) String password,
                      @NotEmpty Set<@NotBlank String> roles) {
    }

    record UpdateUser(@Size(max = 120) String displayName, Set<@NotBlank String> roles, Boolean enabled, Boolean unlock) {
    }

    private final UserAdministration admin;

    AdminUserController(UserAdministration admin) {
        this.admin = admin;
    }

    @GetMapping("/users")
    List<UserAdministration.UserView> users() {
        return admin.list();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    UserAdministration.UserView create(@Valid @RequestBody CreateUser body, @AuthenticationPrincipal AuthenticatedUser user) {
        return admin.create(new UserAdministration.Create(body.email(), body.displayName(), body.password(), body.roles()), user.id());
    }

    @PatchMapping("/users/{id}")
    UserAdministration.UserView update(@PathVariable UUID id, @Valid @RequestBody UpdateUser body,
                                       @AuthenticationPrincipal AuthenticatedUser user) {
        return admin.update(id, new UserAdministration.Update(body.displayName(), body.roles(), body.enabled(), body.unlock()), user.id());
    }

    @GetMapping("/roles")
    List<UserAdministration.RoleView> roles() {
        return admin.roles();
    }
}
