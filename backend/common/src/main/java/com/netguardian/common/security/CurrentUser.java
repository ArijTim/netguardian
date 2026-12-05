package com.netguardian.common.security;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** The authenticated end user, read from the validated JWT (claims: sub, username, roles). */
public record CurrentUser(UUID id, String username, List<String> roles) {

    public boolean hasRole(String role) {
        return roles.contains(Roles.ADMIN) || roles.contains(role);
    }

    public boolean isAdmin() {
        return roles.contains(Roles.ADMIN);
    }

    /** Empty for anonymous or internal (service-to-service) calls. */
    public static Optional<CurrentUser> get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            var token = jwt.getToken();
            List<String> roles = Optional.ofNullable(token.getClaimAsStringList("roles")).orElse(List.of());
            return Optional.of(new CurrentUser(UUID.fromString(token.getSubject()), token.getClaimAsString("username"), roles));
        }
        return Optional.empty();
    }

    public static CurrentUser require() {
        return get().orElseThrow(() -> new IllegalStateException("No authenticated user in context"));
    }
}
