package com.stratum.auth.api;

import java.util.Set;
import java.util.UUID;

/**
 * The authenticated caller, reconstructed from the access token on every request. Permissions are carried
 * in the token, so authorization needs no database lookup; changes apply at the next token refresh (≤ 15 min).
 */
public record AuthenticatedUser(UUID id, String email, String displayName, Set<String> roles, Set<String> permissions) {

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }
}
