package com.netguardian.monitoring.config;

import com.netguardian.common.client.InternalClients;
import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.monitoring.web.Dtos.IncidentSummary;
import com.netguardian.monitoring.web.Dtos.SiblingDevice;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Configuration
public class MonitoringConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Plain builder for static URLs (the Python collector is not registered in Eureka). */
    @Bean
    @org.springframework.context.annotation.Primary
    RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }

    /** Eureka-resolved builder for sibling services (http://device-service, ...). */
    @Bean("loadBalanced")
    @LoadBalanced
    RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }

    /** Reads from device-service and incident-service. An interface so tests can stub it. */
    public interface Siblings {
        /** Empty when device-service is unreachable (callers then report "no data" rather than wrong numbers). */
        Optional<List<SiblingDevice>> devices();

        Optional<IncidentSummary> incidentSummary(Instant previousAt);

        /** Interfaces with their device name (device-service owns interface metadata). */
        Optional<List<com.netguardian.monitoring.web.Dtos.SiblingInterface>> interfaces(java.util.UUID deviceId);
    }

    @Component
    static class RestSiblings implements Siblings {
        private static final Logger log = LoggerFactory.getLogger(RestSiblings.class);
        private final RestClient devices;
        private final RestClient incidents;

        RestSiblings(@org.springframework.beans.factory.annotation.Qualifier("loadBalanced") RestClient.Builder lb, NetGuardianSecurityProperties security,
                     @Value("${netguardian.services.device-service}") String deviceUrl,
                     @Value("${netguardian.services.incident-service}") String incidentUrl) {
            this.devices = InternalClients.create(lb, deviceUrl, security.getInternalToken(), Duration.ofSeconds(5));
            this.incidents = InternalClients.create(lb, incidentUrl, security.getInternalToken(), Duration.ofSeconds(5));
        }

        @Override
        public Optional<List<SiblingDevice>> devices() {
            try {
                return Optional.ofNullable(devices.get().uri("/internal/devices").retrieve().body(new ParameterizedTypeReference<List<SiblingDevice>>() { }));
            } catch (RuntimeException e) {
                log.warn("device-service unavailable: {}", e.getMessage());
                return Optional.empty();
            }
        }

        @Override
        public Optional<List<com.netguardian.monitoring.web.Dtos.SiblingInterface>> interfaces(java.util.UUID deviceId) {
            try {
                return Optional.ofNullable(devices.get().uri(u -> u.path("/internal/interfaces").queryParamIfPresent("deviceId", Optional.ofNullable(deviceId)).build())
                        .retrieve().body(new ParameterizedTypeReference<List<com.netguardian.monitoring.web.Dtos.SiblingInterface>>() { }));
            } catch (RuntimeException e) {
                log.warn("device-service unavailable: {}", e.getMessage());
                return Optional.empty();
            }
        }

        @Override
        public Optional<IncidentSummary> incidentSummary(Instant previousAt) {
            try {
                return Optional.ofNullable(incidents.get().uri("/internal/summary?previousAt={t}", previousAt).retrieve().body(IncidentSummary.class));
            } catch (RuntimeException e) {
                log.warn("incident-service unavailable: {}", e.getMessage());
                return Optional.empty();
            }
        }
    }
}
