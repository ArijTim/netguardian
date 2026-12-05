package com.netguardian.gateway;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "netguardian.gateway")
public record GatewayProperties(String jwtSecret, List<String> corsAllowedOrigins, int rateLimitPerMinute, int loginRateLimitPerMinute,
                                List<String> trustedProxies) {

    public GatewayProperties {
        trustedProxies = trustedProxies == null ? List.of() : trustedProxies.stream().map(String::trim).filter(p -> !p.isEmpty()).toList();
    }
}
