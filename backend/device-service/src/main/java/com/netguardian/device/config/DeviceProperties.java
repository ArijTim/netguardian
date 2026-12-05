package com.netguardian.device.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "netguardian")
public record DeviceProperties(Credentials credentials, Discovery discovery, Services services) {

    public record Credentials(String encryptionKey, short keyVersion) { }

    public record Discovery(boolean allowNonPrivate, int maxRatePps) { }

    public record Services(String collectorUrl, String monitoringService, String incidentService, int timeoutSeconds) { }
}
