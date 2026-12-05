package com.netguardian.common.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Shared security settings, bound from {@code netguardian.security.*} (environment variables in Docker).
 */
@ConfigurationProperties(prefix = "netguardian.security")
public class NetGuardianSecurityProperties {

    /** HS256 secret shared by auth-service (issuer) and every resource server. At least 32 bytes. */
    private String jwtSecret;
    /** Shared secret expected in the X-Internal-Token header on /internal/** endpoints. */
    private String internalToken;
    /** Extra ant patterns reachable without authentication (e.g. /auth/login). */
    private List<String> publicPaths = new ArrayList<>();

    public String getJwtSecret() { return jwtSecret; }
    public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }
    public String getInternalToken() { return internalToken; }
    public void setInternalToken(String internalToken) { this.internalToken = internalToken; }
    public List<String> getPublicPaths() { return publicPaths; }
    public void setPublicPaths(List<String> publicPaths) { this.publicPaths = publicPaths; }
}
