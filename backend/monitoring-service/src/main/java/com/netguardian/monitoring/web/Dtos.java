package com.netguardian.monitoring.web;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shapes of docs/API_CONTRACTS.md (monitoring-service section). */
public final class Dtos {

    private Dtos() {
    }

    public static final String SEVERITY = "INFO|WARNING|HIGH|CRITICAL";
    public static final String DEVICE_TYPE = "ROUTER|SWITCH|FIREWALL|SERVER|ACCESS_POINT|LINUX_HOST|VIRTUAL_MACHINE";

    public record MonitoringConfig(
            boolean icmpEnabled,
            @Min(10) @Max(3600) int icmpIntervalS,
            @Min(100) @Max(10000) int icmpTimeoutMs,
            @Min(1) @Max(20) int icmpPacketCount,
            boolean snmpEnabled,
            @Min(30) @Max(3600) int snmpIntervalS,
            @Min(200) @Max(15000) int snmpTimeoutMs,
            @Min(0) @Max(5) int snmpRetries,
            @Min(1) @Max(20) int failureThreshold,
            @Min(1) @Max(20) int recoveryThreshold,
            @DecimalMin("1") @DecimalMax("60000") double latencyWarningMs,
            @DecimalMin("0") @DecimalMax("100") double lossWarningPct,
            int version) {
        public static MonitoringConfig defaults() {
            return new MonitoringConfig(true, 60, 1000, 4, false, 300, 2000, 1, 3, 2, 150, 5, -1);
        }
    }

    public record DeviceMonitoringState(UUID deviceId, String status, int consecutiveFailures, int consecutiveSuccesses, Instant lastCheckAt,
                                        Instant lastSuccessAt, Instant lastStatusChangeAt, Double lastRttMs, Double lastLossPct,
                                        Double availabilityPct24h) { }

    public record MonitoringCheck(long id, UUID deviceId, String type, Instant startedAt, int durationMs, boolean success, Integer packetsSent,
                                  Integer packetsReceived, Double packetLossPct, Double rttMinMs, Double rttAvgMs, Double rttMaxMs,
                                  String errorCode, String errorMessage, String source) { }

    public record StatusTransition(UUID deviceId, String deviceName, String fromStatus, String toStatus, String reason, Instant occurredAt) { }

    public record Point(Instant ts, Double value, Double min, Double max) { }

    public record Series(String metricKey, String unit, String source, String resolution, String deviceId, UUID interfaceId, String label,
                         List<Point> points) { }

    public record Kpi(double value, Double previous, String status) { }

    public record OverviewKpis(Map<String, Instant> range, Kpi totalDevices, Kpi devicesUp, Kpi devicesDown, Kpi devicesWarning,
                               Kpi activeIncidents, Kpi avgAvailabilityPct, Map<String, Long> statusDistribution,
                               Map<String, Long> alertsBySeverity, List<String> dataSources) { }

    public record CollectorHealth(String status, String mode, Instant lastPollAt, long pollingDevices) { }

    public record InterfaceStatus(UUID id, UUID deviceId, int ifIndex, String name, String description, String alias, Long speedBps,
                                  String macAddress, String adminStatus, String operStatus, boolean monitored, Instant lastChange,
                                  String deviceName, Double inBps, Double outBps, Double utilInPct, Double utilOutPct, Double inErrorsPerS,
                                  Double outErrorsPerS, Double inDiscardsPerS, Double outDiscardsPerS, Instant lastSampleAt, String source) { }

    public record InterfaceEvent(UUID interfaceId, String adminStatus, String operStatus, Instant occurredAt) { }

    public record MonitoringRule(UUID id, String name, String metricKey, String comparator, double threshold, int sustainS, String severity,
                                 String deviceType, UUID deviceId, boolean autoIncident, boolean enabled) { }

    public record RuleRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Pattern(regexp = "^[a-z][a-z0-9_.]{1,63}$", message = "Unknown metric key format") String metricKey,
            @NotNull @Pattern(regexp = "GT|GTE|LT|LTE") String comparator,
            @NotNull Double threshold,
            @PositiveOrZero int sustainS,
            @NotNull @Pattern(regexp = SEVERITY) String severity,
            @Pattern(regexp = DEVICE_TYPE) String deviceType,
            UUID deviceId,
            boolean autoIncident,
            boolean enabled) { }

    public record Anomaly(UUID id, UUID deviceId, String deviceName, UUID interfaceId, String metricKey, String method, double observedValue,
                          Double baselineValue, Double expectedLow, Double expectedHigh, Double score, String severity, String explanation,
                          String status, Instant firstDetectedAt, Instant lastDetectedAt, int occurrenceCount, UUID alertId, String source) { }

    /** Internal: per-device summary for topology nodes. */
    public record DeviceMetricsSummary(UUID deviceId, Double cpuUtilPct, Double availabilityPct24h) { }

    // -------------------------------------------------------------- shapes read from sibling services
    public record SiblingDevice(UUID id, String name, String type, String status, String environment, boolean monitoringEnabled,
                                Instant createdAt) { }

    public record SiblingInterface(UUID id, UUID deviceId, String deviceName, int ifIndex, String name, String description, String alias,
                                   Long speedBps, String macAddress, String adminStatus, String operStatus, boolean monitored, Instant lastChange) { }

    public record IncidentSummary(long openIncidents, long openIncidentsAt, boolean criticalOpen, Map<String, Long> alertsBySeverity) { }
}
