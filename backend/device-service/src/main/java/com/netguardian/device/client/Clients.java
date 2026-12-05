package com.netguardian.device.client;

import com.netguardian.common.client.InternalClients;
import com.netguardian.common.web.ApiException;
import com.netguardian.device.config.DeviceProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Outbound calls of device-service. Every call has a timeout; failures degrade gracefully or surface as 502. */
public final class Clients {

    private Clients() {
    }

    // ------------------------------------------------------------------ Python collector (static URL, no Eureka)
    public record IcmpTarget(UUID deviceId, String ip) { }
    public record IcmpCheckRequest(List<IcmpTarget> targets, int count, int timeoutMs, int intervalMs) { }
    public record IcmpResult(UUID deviceId, String ip, boolean reachable, int packetsSent, int packetsReceived, double packetLossPct,
                             Double rttMinMs, Double rttAvgMs, Double rttMaxMs, String error, String source) { }
    public record IcmpCheckResponse(List<IcmpResult> results) { }

    public record SnmpSystem(String sysName) { }
    public record SnmpCollectResponse(boolean success, SnmpSystem system, String error) { }
    public record SnmpProbe(boolean ok, String sysName, String error) { }
    public record DiscoveryStart(UUID jobId, String cidr, int timeoutMs, int ratePps, Map<String, Object> snmp) { }
    public record DiscoveryHost(String ip, String mac, String hostname, Double rttMs, String sysName, String sysDescr, String sysObjectId,
                                String vendor, String suggestedType, String typeConfidence) { }
    public record DiscoveryStatusResponse(UUID jobId, String status, int totalHosts, int scannedHosts, List<DiscoveryHost> hosts, String error) { }

    @Component
    public static class CollectorClient {
        private final RestClient client;

        public CollectorClient(RestClient.Builder builder, DeviceProperties props, @Qualifier("internalToken") String token) {
            this.client = InternalClients.create(builder, props.services().collectorUrl(), token, Duration.ofSeconds(props.services().timeoutSeconds()));
        }

        public IcmpResult ping(UUID deviceId, String ip) {
            try {
                IcmpCheckResponse res = client.post().uri("/api/monitoring/icmp/check")
                        .body(new IcmpCheckRequest(List.of(new IcmpTarget(deviceId, ip)), 4, 1000, 200))
                        .retrieve().body(IcmpCheckResponse.class);
                if (res == null || res.results() == null || res.results().isEmpty()) throw unavailable("empty response");
                return res.results().get(0);
            } catch (RestClientException e) {
                throw unavailable(e.getMessage());
            }
        }

        /** One-off SNMP "system" group read (sysName…) for the connectivity test. Never throws: failures are reported. */
        public SnmpProbe snmpSystem(UUID deviceId, String ip, Map<String, Object> credential) {
            try {
                SnmpCollectResponse res = client.post().uri("/api/monitoring/snmp/collect")
                        .body(Map.of("deviceId", deviceId, "ip", ip, "timeoutMs", 2000, "retries", 1, "profile", List.of("system"), "credential", credential))
                        .retrieve().body(SnmpCollectResponse.class);
                if (res == null) return new SnmpProbe(false, null, "Empty collector response");
                return new SnmpProbe(res.success(), res.system() == null ? null : res.system().sysName(), res.error());
            } catch (RestClientException e) {
                return new SnmpProbe(false, null, "Collector unavailable");
            }
        }

        public void startDiscovery(DiscoveryStart req) {
            try {
                client.post().uri("/api/discovery/start").body(req).retrieve().toBodilessEntity();
            } catch (RestClientException e) {
                throw unavailable(e.getMessage());
            }
        }

        public DiscoveryStatusResponse discoveryStatus(UUID jobId) {
            try {
                return client.get().uri("/api/discovery/jobs/{id}", jobId).retrieve().body(DiscoveryStatusResponse.class);
            } catch (RestClientException e) {
                throw unavailable(e.getMessage());
            }
        }

        private static ApiException unavailable(String why) {
            LoggerFactory.getLogger(CollectorClient.class).warn("Collector call failed: {}", why);
            return new ApiException(HttpStatus.BAD_GATEWAY, "Collector unavailable",
                    "The monitoring collector (python-monitoring) did not answer. Check that it is running.");
        }
    }

    // ------------------------------------------------------------------ sibling services (via Eureka)
    public record DeviceMetricsSummary(UUID deviceId, Double cpuUtilPct, Double availabilityPct24h) { }

    @Component
    public static class SiblingClient {
        private static final Logger log = LoggerFactory.getLogger(SiblingClient.class);
        private final RestClient monitoring;
        private final RestClient incident;

        public SiblingClient(@Qualifier("loadBalanced") RestClient.Builder lb, DeviceProperties props, @Qualifier("internalToken") String token) {
            Duration t = Duration.ofSeconds(3);
            this.monitoring = InternalClients.create(lb, props.services().monitoringService(), token, t);
            this.incident = InternalClients.create(lb, props.services().incidentService(), token, t);
        }

        /** Latest CPU and 24 h availability per device for topology nodes; empty when monitoring is down. */
        public Map<UUID, DeviceMetricsSummary> metricsSummary() {
            try {
                List<DeviceMetricsSummary> list = monitoring.get().uri("/internal/monitoring/summary").retrieve()
                        .body(new ParameterizedTypeReference<>() { });
                return list == null ? Map.of() : list.stream().collect(java.util.stream.Collectors.toMap(DeviceMetricsSummary::deviceId, s -> s, (a, b) -> a));
            } catch (RuntimeException e) {
                log.debug("monitoring summary unavailable: {}", e.getMessage());
                return Map.of();
            }
        }

        public long openIncidentCount(UUID deviceId) {
            try {
                Long n = incident.get().uri("/internal/incidents/open-count?deviceId={id}", deviceId).retrieve().body(Long.class);
                return n == null ? 0 : n;
            } catch (RuntimeException e) {
                log.debug("incident count unavailable: {}", e.getMessage());
                return 0;
            }
        }

        /** Purge monitoring history of a deleted device. Best effort: monitoring also ignores unknown devices. */
        public void purgeMonitoring(UUID deviceId) {
            try {
                monitoring.delete().uri("/internal/monitoring/devices/{id}", deviceId).retrieve().toBodilessEntity();
            } catch (RuntimeException e) {
                log.warn("Could not purge monitoring data of device {}: {}", deviceId, e.getMessage());
            }
        }
    }
}
