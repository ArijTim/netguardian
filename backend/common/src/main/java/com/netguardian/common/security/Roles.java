package com.netguardian.common.security;

/**
 * Platform roles and the SpEL expressions used in {@code @PreAuthorize}.
 * ADMIN implicitly holds every capability (see docs/ARCHITECTURE.md §4).
 */
public final class Roles {

    public static final String ADMIN = "ADMIN";
    public static final String NETWORK_ADMIN = "NETWORK_ADMIN";
    public static final String NETWORK_OPERATOR = "NETWORK_OPERATOR";
    public static final String VIEWER = "VIEWER";
    /** Pseudo-role granted to service-to-service calls carrying a valid X-Internal-Token. */
    public static final String INTERNAL = "INTERNAL";

    public static final String IS_ADMIN = "hasRole('ADMIN')";
    public static final String CAN_MANAGE = "hasAnyRole('ADMIN','NETWORK_ADMIN')";
    public static final String CAN_OPERATE = "hasAnyRole('ADMIN','NETWORK_ADMIN','NETWORK_OPERATOR')";
    public static final String CAN_READ = "hasAnyRole('ADMIN','NETWORK_ADMIN','NETWORK_OPERATOR','VIEWER')";

    private Roles() {
    }
}
