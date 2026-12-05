package com.netguardian.auth.web;

import com.netguardian.auth.domain.User;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Request/response shapes of docs/API_CONTRACTS.md (auth-service section). */
public final class Dtos {

    private Dtos() {
    }

    public static final String USERNAME_REGEX = "^[A-Za-z0-9._-]{3,50}$";
    public static final List<String> ROLE_ORDER = List.of("ADMIN", "NETWORK_ADMIN", "NETWORK_OPERATOR", "VIEWER");

    public record LoginRequest(@NotBlank @Size(max = 50) String username, @NotBlank @Size(max = 128) String password) {
    }

    public record RegisterRequest(
            @NotBlank @Pattern(regexp = USERNAME_REGEX, message = "3–50 letters, digits, dot, dash, underscore") String username,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(max = 120) String fullName,
            @NotBlank String password) {
    }

    public record UpdateMeRequest(@NotBlank @Email @Size(max = 255) String email, @NotBlank @Size(max = 120) String fullName,
                                  Map<String, Object> preferences) {
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {
    }

    public record UserRequest(
            @Pattern(regexp = USERNAME_REGEX, message = "3–50 letters, digits, dot, dash, underscore") String username,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(max = 120) String fullName,
            String password,
            Boolean enabled,
            @NotEmpty(message = "Select at least one role") Set<@Pattern(regexp = "ADMIN|NETWORK_ADMIN|NETWORK_OPERATOR|VIEWER") String> roles) {
    }

    public record UserDto(UUID id, String username, String email, String fullName, List<String> roles, boolean enabled,
                          Instant lastLoginAt, Instant createdAt, Map<String, Object> preferences) {
        public static UserDto of(User u) {
            List<String> roles = ROLE_ORDER.stream().filter(u.roleNames()::contains).toList();
            return new UserDto(u.getId(), u.getUsername(), u.getEmail(), u.getFullName(), roles, u.isEnabled(),
                    u.getLastLoginAt(), u.getCreatedAt(), u.getPreferences());
        }
    }

    public record UserSummary(UUID id, String username, String fullName) {
        public static UserSummary of(User u) {
            return new UserSummary(u.getId(), u.getUsername(), u.getFullName());
        }
    }

    public record AuthResponse(String accessToken, String tokenType, Instant expiresAt, UserDto user) {
    }

    public record AuditEventDto(long id, String service, Instant occurredAt, String actorUsername, String action,
                                String resourceType, String resourceId, String clientIp, Map<String, Object> details) {
    }
}
