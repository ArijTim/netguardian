package com.netguardian.monitoring.polling;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.netguardian.common.client.InternalClients;
import com.netguardian.common.security.NetGuardianSecurityProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Everything the polling engine needs from other processes, behind one interface so the engine can be tested
 * without the Python collector, device-service or incident-service.
 */
public interface PollingPorts {

    // ------------------------------------------------------------------ shapes
    @JsonIgnoreProperties(ignoreUnknown = true)
    record MonitorableDevice(UUID id, String name, String ipAddress, String type, String environment, UUID credentialId) { }

    record IcmpTarget(UUID deviceId, String ip) { }

    record IcmpRequest(List<IcmpTarget> targets, int count, int timeoutMs, int intervalMs) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record IcmpResult(UUID deviceId, String ip, boolean reachable, int packetsSent, int packetsReceived, double packetLossPct,
                      Double rttMinMs, Double rttAvgMs, Double rttMaxMs, Instant startedAt, int durationMs, String error, String source) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record IcmpResponse(List<IcmpResult> results) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Credential(String version, int port, String community, String username, String securityLevel, String authProtocol,
                      String authKey, String privProtocol, String privKey) {
        @Override
        public String toString() {
            return "Credential[" + version + "]"; // never log secrets
        }
    }

    record SnmpRequest(UUID deviceId, String ip, int timeoutMs, int retries, List<String> profile, Credential credential) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Counter(String value, int bits) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SnmpInterface(int ifIndex, String name, String descr, String alias, Integer type, Integer mtu, Long speedBps, String mac,
                         String adminStatus, String operStatus, Map<String, Counter> counters, Long counterDiscontinuityTime) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SnmpSystem(String sysDescr, String sysObjectId, String sysName, Long sysUpTimeTicks, String sysLocation) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SnmpHost(Double cpuUtilPct, Double memUtilPct) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SnmpResponse(UUID deviceId, Instant collectedAt, int durationMs, boolean success, String source, SnmpSystem system,
                        List<SnmpInterface> interfaces, SnmpHost host, List<String> unsupported, String error, String errorCode) { }

    record InventoryInterface(int ifIndex, String name, String description, String alias, Integer ifType, Long speedBps, String macAddress,
                              Integer mtu, String adminStatus, String operStatus) { }

    record Inventory(String sysName, String sysDescr, String sysObjectId, Long uptimeSeconds, List<InventoryInterface> interfaces) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KnownInterface(UUID id, int ifIndex, String name, Long speedBps, boolean monitored) { }

    record AlertSignal(String fingerprint, String source, String severity, String title, String message, UUID deviceId, String deviceName,
                       UUID interfaceId, String metricKey, Double observedValue, Double thresholdValue, UUID ruleId, UUID anomalyId,
                       boolean autoIncident, String dataSource) { }

    record SeriesPoint(Instant ts, Double value) { }

    record SeriesIn(UUID deviceId, UUID interfaceId, String metricKey, String source, List<SeriesPoint> points) { }

    record AnalysisRequest(List<SeriesIn> series, List<String> methods, String sensitivity, int minPoints) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record AnomalyOut(UUID deviceId, UUID interfaceId, String metricKey, String method, double observedValue, Double baselineValue,
                      Double expectedLow, Double expectedHigh, Double score, String severity, Instant detectedAt, String direction,
                      String fingerprint, String explanation, String source) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Skipped(UUID deviceId, UUID interfaceId, String metricKey, String reason) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record AnalysisResponse(List<AnomalyOut> anomalies, List<Skipped> skipped) { }

    // ------------------------------------------------------------------ operations
    List<MonitorableDevice> monitorableDevices();

    IcmpResponse icmp(IcmpRequest request);

    Credential credential(UUID credentialId);

    SnmpResponse snmp(SnmpRequest request);

    List<KnownInterface> pushInventory(UUID deviceId, Inventory inventory);

    void pushStatus(UUID deviceId, String status, Instant lastSuccessfulCheck, Instant lastStatusChange);

    void raiseAlert(AlertSignal signal);

    void clearAlert(String fingerprint);

    AnalysisResponse analyze(AnalysisRequest request);

    // ------------------------------------------------------------------ HTTP implementation
    @Component
    class Http implements PollingPorts {
        private static final Logger log = LoggerFactory.getLogger(Http.class);
        private final RestClient collector;
        private final RestClient devices;
        private final RestClient incidents;

        public Http(RestClient.Builder plain, @Qualifier("loadBalanced") RestClient.Builder lb, NetGuardianSecurityProperties security,
                    @Value("${netguardian.services.collector-url}") String collectorUrl,
                    @Value("${netguardian.services.device-service}") String deviceUrl,
                    @Value("${netguardian.services.incident-service}") String incidentUrl,
                    @Value("${netguardian.polling.collector-timeout-seconds:60}") int collectorTimeout) {
            String token = security.getInternalToken();
            this.collector = InternalClients.create(plain, collectorUrl, token, Duration.ofSeconds(collectorTimeout));
            this.devices = InternalClients.create(lb, deviceUrl, token, Duration.ofSeconds(5));
            this.incidents = InternalClients.create(lb, incidentUrl, token, Duration.ofSeconds(5));
        }

        @Override
        public List<MonitorableDevice> monitorableDevices() {
            return devices.get().uri("/internal/devices/monitorable").retrieve().body(new ParameterizedTypeReference<>() { });
        }

        @Override
        public IcmpResponse icmp(IcmpRequest request) {
            return collector.post().uri("/api/monitoring/icmp/check").body(request).retrieve().body(IcmpResponse.class);
        }

        @Override
        public Credential credential(UUID credentialId) {
            return devices.get().uri("/internal/credentials/{id}/secret", credentialId).retrieve().body(Credential.class);
        }

        @Override
        public SnmpResponse snmp(SnmpRequest request) {
            return collector.post().uri("/api/monitoring/snmp/collect").body(request).retrieve().body(SnmpResponse.class);
        }

        @Override
        public List<KnownInterface> pushInventory(UUID deviceId, Inventory inventory) {
            return devices.put().uri("/internal/devices/{id}/snmp-inventory", deviceId).body(inventory).retrieve()
                    .body(new ParameterizedTypeReference<>() { });
        }

        @Override
        public void pushStatus(UUID deviceId, String status, Instant lastSuccessfulCheck, Instant lastStatusChange) {
            var body = new java.util.HashMap<String, Object>();
            body.put("status", status);
            body.put("lastSuccessfulCheck", lastSuccessfulCheck);
            body.put("lastStatusChange", lastStatusChange);
            devices.patch().uri("/internal/devices/{id}/status", deviceId).body(body).retrieve().toBodilessEntity();
        }

        @Override
        public void raiseAlert(AlertSignal signal) {
            incidents.post().uri("/internal/alerts").body(signal).retrieve().toBodilessEntity();
        }

        @Override
        public AnalysisResponse analyze(AnalysisRequest request) {
            return collector.post().uri("/api/ai/anomalies/analyze").body(request).retrieve().body(AnalysisResponse.class);
        }

        @Override
        public void clearAlert(String fingerprint) {
            try {
                incidents.post().uri("/internal/alerts/{fp}/resolve", fingerprint).retrieve().toBodilessEntity();
            } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
                log.debug("no open alert {}", fingerprint); // already resolved: idempotent
            }
        }
    }
}
