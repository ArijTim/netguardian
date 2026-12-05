package com.netguardian.auth.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "netguardian.auth")
public record AuthProperties(int tokenTtlMinutes, boolean registrationEnabled, int maxFailedLogins, int lockoutMinutes, Admin admin) {

    public record Admin(String username, String email, String password) {
    }

    /** "service-id:label" pairs whose /internal/audit endpoints are merged into GET /audit. */
    @ConfigurationProperties(prefix = "netguardian.services")
    public record Services(List<String> auditSources) {
    }
}
