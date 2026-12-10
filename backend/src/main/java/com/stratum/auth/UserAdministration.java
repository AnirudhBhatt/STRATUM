package com.stratum.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stratum.audit.AuditRecorder;
import com.stratum.auth.domain.Permission;
import com.stratum.auth.domain.RefreshTokenRepository;
import com.stratum.auth.domain.Role;
import com.stratum.auth.domain.RoleRepository;
import com.stratum.auth.domain.User;
import com.stratum.auth.domain.UserRepository;
import com.stratum.auth.security.TokenDenyList;
import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

/**
 * User and role administration (USER_MANAGE). Guards against locking the system out: nobody can disable
 * themselves or remove their own Administrator role. Disabling a user revokes their refresh tokens, and disabling
 * them or changing their roles revokes the access tokens they hold, so old permissions stop working at once.
 */
@Service
public class UserAdministration {

    static final String ADMIN_ROLE = "ADMINISTRATOR";

    public record UserView(UUID id, String email, String displayName, Set<String> roles, boolean enabled,
                           boolean locked, Instant lastLoginAt, Instant createdAt) {
    }

    public record RoleView(String code, String name, String description, Set<String> permissions) {
    }

    public record Create(String email, String displayName, String password, Set<String> roles) {
    }

    public record Update(String displayName, Set<String> roles, Boolean enabled, Boolean unlock) {
    }

    private final UserRepository users;
    private final RoleRepository roles;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TokenDenyList denyList;

    UserAdministration(UserRepository users, RoleRepository roles, RefreshTokenRepository refreshTokens,
                       PasswordEncoder passwordEncoder, AuditRecorder audit, Clock clock, TokenDenyList denyList) {
        this.denyList = denyList;
        this.users = users;
        this.roles = roles;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<UserView> list() {
        Instant now = clock.instant();
        return users.findAll().stream().sorted(Comparator.comparing(User::getEmail)).map(u -> view(u, now)).toList();
    }

    @Transactional(readOnly = true)
    public List<RoleView> roles() {
        return roles.findAll().stream().sorted(Comparator.comparing(Role::getId))
                .map(r -> new RoleView(r.getCode(), r.getName(), r.getDescription(),
                        r.getPermissions().stream().map(Permission::getCode).collect(Collectors.toCollection(TreeSet::new))))
                .toList();
    }

    @Transactional
    public UserView create(Create request, UUID actorId) {
        Instant now = clock.instant();
        if (users.findByEmailIgnoreCase(request.email()).isPresent()) {
            throw new StratumException(ErrorCode.EMAIL_IN_USE, "A user with this email already exists");
        }
        User user = users.save(new User(request.email(), request.displayName().trim(),
                passwordEncoder.encode(request.password()), resolveRoles(request.roles()), now));
        audit.record(actorId, "USER_CREATED", "USER", user.getId().toString(),
                Map.of("email", user.getEmail(), "roles", new TreeSet<>(request.roles())));
        return view(user, now);
    }

    @Transactional
    public UserView update(UUID id, Update request, UUID actorId) {
        Instant now = clock.instant();
        User user = users.findById(id).orElseThrow(() -> new StratumException(ErrorCode.RESOURCE_NOT_FOUND, "No user " + id));
        Map<String, Object> changes = new LinkedHashMap<>();
        boolean self = id.equals(actorId);
        if (request.displayName() != null && !request.displayName().isBlank()) {
            user.rename(request.displayName().trim(), now);
            changes.put("displayName", user.getDisplayName());
        }
        if (request.roles() != null) {
            if (self && !request.roles().contains(ADMIN_ROLE)) {
                throw new StratumException(ErrorCode.SELF_LOCKOUT, "You cannot remove your own Administrator role");
            }
            user.assignRoles(resolveRoles(request.roles()), now);
            changes.put("roles", new TreeSet<>(request.roles()));
        }
        if (request.enabled() != null && request.enabled() != user.isEnabled()) {
            if (self && !request.enabled()) {
                throw new StratumException(ErrorCode.SELF_LOCKOUT, "You cannot disable your own account");
            }
            user.setEnabled(request.enabled(), now);
            if (!request.enabled()) {
                refreshTokens.revokeAllForUser(id, now);
            }
            changes.put("enabled", request.enabled());
        }
        if (Boolean.TRUE.equals(request.unlock())) {
            user.unlock(now);
            changes.put("unlocked", true);
        }
        if (changes.containsKey("roles") || Boolean.FALSE.equals(changes.get("enabled"))) {
            denyList.revokeUser(id);   // a role change reaches the user on their next sign-in or refresh
        }
        if (!changes.isEmpty()) {
            audit.record(actorId, "USER_UPDATED", "USER", id.toString(), changes);
        }
        return view(user, now);
    }

    private Set<Role> resolveRoles(Set<String> codes) {
        if (codes == null || codes.isEmpty()) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, "A user needs at least one role");
        }
        return codes.stream().map(code -> roles.findByCode(code)
                        .orElseThrow(() -> new StratumException(ErrorCode.INVALID_REQUEST, "Unknown role " + code)))
                .collect(Collectors.toSet());
    }

    private static UserView view(User u, Instant now) {
        return new UserView(u.getId(), u.getEmail(), u.getDisplayName(),
                u.getRoles().stream().map(Role::getCode).collect(Collectors.toCollection(TreeSet::new)),
                u.isEnabled(), u.isLocked(now), u.getLastLoginAt(), u.getCreatedAt());
    }
}
