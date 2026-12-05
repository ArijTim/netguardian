package com.netguardian.monitoring.polling;

import com.netguardian.monitoring.polling.PollingPorts.AlertSignal;
import com.netguardian.monitoring.polling.PollingPorts.AnalysisRequest;
import com.netguardian.monitoring.polling.PollingPorts.AnalysisResponse;
import com.netguardian.monitoring.polling.PollingPorts.AnomalyOut;
import com.netguardian.monitoring.polling.PollingPorts.MonitorableDevice;
import com.netguardian.monitoring.polling.PollingPorts.SeriesIn;
import com.netguardian.monitoring.polling.PollingPorts.SeriesPoint;
import com.netguardian.monitoring.service.EventStream;
import com.netguardian.monitoring.service.MetricStore;
import com.netguardian.monitoring.web.Dtos.Series;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Periodic anomaly detection. Sends each device's recent series (5-minute buckets) to the Python analyzer and
 * reconciles the answer with the {@code anomaly} table:
 * <ul>
 *   <li>new fingerprint → ACTIVE anomaly + ANOMALY alert (never an automatic incident: a statistical anomaly is not an incident);</li>
 *   <li>known ACTIVE fingerprint → updated in place (occurrences, last seen, severity only escalates) — no duplicate;</li>
 *   <li>analysed series whose ACTIVE anomaly is no longer reported → CLEARED and its alert resolved.</li>
 * </ul>
 */
@Component
public class AnomalyService {

    private static final Logger log = LoggerFactory.getLogger(AnomalyService.class);
    static final List<String> DEVICE_KEYS = List.of("icmp.reachable", "icmp.rtt_avg_ms", "icmp.loss_pct", "cpu.util_pct", "mem.util_pct");
    static final List<String> INTERFACE_KEYS = List.of("if.in_bps", "if.out_bps", "if.util_in_pct", "if.in_errors", "if.out_errors", "if.in_discards");
    private static final List<String> SEVERITY_ORDER = List.of("INFO", "WARNING", "HIGH", "CRITICAL");
    private static final int DEVICES_PER_REQUEST = 20;

    private final PollingPorts ports;
    private final MetricStore metrics;
    private final EventStream stream;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean enabled;
    private final String sensitivity;
    private final Duration window;

    public AnomalyService(PollingPorts ports, MetricStore metrics, EventStream stream, JdbcTemplate jdbc, TransactionTemplate tx, Clock clock,
                          @Value("${netguardian.anomaly.enabled:true}") boolean enabled,
                          @Value("${netguardian.anomaly.sensitivity:medium}") String sensitivity,
                          @Value("${netguardian.anomaly.window-hours:24}") int windowHours) {
        this.ports = ports;
        this.metrics = metrics;
        this.stream = stream;
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.enabled = enabled;
        this.sensitivity = sensitivity;
        this.window = Duration.ofHours(Math.max(2, windowHours));
    }

    @Scheduled(fixedDelayString = "#{${netguardian.anomaly.interval-minutes:5} * 60000}", initialDelay = 120_000)
    public void scheduled() {
        if (!enabled) return;
        try {
            analyze(null);
        } catch (RuntimeException e) {
            log.warn("anomaly analysis skipped: {}", e.getMessage());
        }
    }

    /** Runs an analysis now (all devices, or one). Returns the ids of anomalies created or updated. */
    public List<UUID> analyze(UUID onlyDevice) {
        List<MonitorableDevice> devices = ports.monitorableDevices().stream().filter(d -> onlyDevice == null || d.id().equals(onlyDevice)).toList();
        Instant to = clock.instant();
        Instant from = to.minus(window);
        List<UUID> touched = new ArrayList<>();
        for (int i = 0; i < devices.size(); i += DEVICES_PER_REQUEST) {
            List<MonitorableDevice> batch = devices.subList(i, Math.min(devices.size(), i + DEVICES_PER_REQUEST));
            List<SeriesIn> series = new ArrayList<>();
            for (MonitorableDevice d : batch) series.addAll(seriesOf(d.id(), from, to));
            if (series.isEmpty()) continue;
            AnalysisResponse res = ports.analyze(new AnalysisRequest(series, List.of("ZSCORE", "EWMA", "ISOLATION_FOREST"), sensitivity, 30));
            Set<String> skipped = res.skipped() == null ? Set.of() : res.skipped().stream()
                    .map(s -> key(s.deviceId(), s.interfaceId(), s.metricKey())).collect(Collectors.toSet());
            Set<String> analysed = series.stream().map(s -> key(s.deviceId(), s.interfaceId(), s.metricKey()))
                    .filter(k -> !skipped.contains(k)).collect(Collectors.toSet());
            Map<UUID, MonitorableDevice> byId = batch.stream().collect(Collectors.toMap(MonitorableDevice::id, d -> d));
            touched.addAll(reconcile(res.anomalies() == null ? List.of() : res.anomalies(), analysed, byId));
        }
        return touched;
    }

    private List<SeriesIn> seriesOf(UUID deviceId, Instant from, Instant to) {
        List<SeriesIn> out = new ArrayList<>();
        for (Series s : metrics.series(deviceId, null, DEVICE_KEYS, from, to, 288)) {
            if (s.points().size() >= 30) out.add(toIn(deviceId, null, s));
        }
        List<UUID> ifaces = jdbc.queryForList("SELECT DISTINCT interface_id FROM metric WHERE device_id = ? AND interface_id IS NOT NULL", UUID.class, deviceId);
        for (UUID ifId : ifaces) {
            for (Series s : metrics.series(deviceId, ifId, INTERFACE_KEYS, from, to, 288)) {
                if (s.points().size() >= 30) out.add(toIn(deviceId, ifId, s));
            }
        }
        return out;
    }

    private static SeriesIn toIn(UUID deviceId, UUID ifId, Series s) {
        return new SeriesIn(deviceId, ifId, s.metricKey(), s.source(), s.points().stream().map(p -> new SeriesPoint(p.ts(), p.value())).toList());
    }

    private List<UUID> reconcile(List<AnomalyOut> found, Set<String> analysed, Map<UUID, MonitorableDevice> devices) {
        List<Runnable> after = new ArrayList<>();
        List<UUID> touched = new ArrayList<>();
        tx.executeWithoutResult(st -> {
            Instant now = clock.instant();
            Set<String> reported = new HashSet<>();
            for (AnomalyOut a : found) {
                reported.add(a.fingerprint());
                MonitorableDevice d = devices.get(a.deviceId());
                List<Map<String, Object>> existing = jdbc.queryForList("SELECT id, severity FROM anomaly WHERE fingerprint = ? AND status = 'ACTIVE'", a.fingerprint());
                Instant at = a.detectedAt() == null ? now : a.detectedAt();
                if (!existing.isEmpty()) {
                    UUID id = (UUID) existing.get(0).get("id");
                    String sev = maxSeverity((String) existing.get(0).get("severity"), a.severity());
                    jdbc.update("""
                            UPDATE anomaly SET last_detected_at = ?, occurrence_count = occurrence_count + 1, observed_value = ?, baseline_value = ?,
                              expected_low = ?, expected_high = ?, score = ?, severity = ?, explanation = ?, method = ? WHERE id = ?""",
                            Timestamp.from(at), a.observedValue(), a.baselineValue(), a.expectedLow(), a.expectedHigh(), a.score(), sev,
                            a.explanation(), a.method(), id);
                    touched.add(id);
                    if (!sev.equals(existing.get(0).get("severity"))) after.add(() -> ports.raiseAlert(alert(a, d, sev))); // escalation
                } else {
                    UUID id = UUID.randomUUID();
                    jdbc.update("""
                            INSERT INTO anomaly (id, device_id, interface_id, metric_key, method, observed_value, baseline_value, expected_low,
                              expected_high, score, severity, explanation, fingerprint, status, first_detected_at, last_detected_at, source)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)""",
                            id, a.deviceId(), a.interfaceId(), a.metricKey(), a.method(), a.observedValue(), a.baselineValue(), a.expectedLow(),
                            a.expectedHigh(), a.score(), a.severity(), a.explanation(), a.fingerprint(), Timestamp.from(at), Timestamp.from(at),
                            a.source() == null ? "REAL" : a.source());
                    touched.add(id);
                    after.add(() -> ports.raiseAlert(alert(a, d, a.severity())));
                    after.add(() -> stream.publish(Map.of("type", "anomaly.detected", "anomaly", Map.of("id", id, "deviceId", a.deviceId(),
                            "metricKey", a.metricKey(), "severity", a.severity(), "explanation", a.explanation()))));
                }
            }
            // clear ACTIVE anomalies of analysed series that are no longer reported
            if (devices.isEmpty()) return;
            for (Map<String, Object> row : jdbc.queryForList("SELECT id, fingerprint, device_id, interface_id, metric_key FROM anomaly WHERE status = 'ACTIVE' AND device_id IN ("
                    + devices.keySet().stream().map(x -> "?").collect(Collectors.joining(",")) + ")", devices.keySet().toArray())) {
                String fp = (String) row.get("fingerprint");
                if (reported.contains(fp)) continue;
                if (!analysed.contains(key((UUID) row.get("device_id"), (UUID) row.get("interface_id"), (String) row.get("metric_key")))) continue;
                jdbc.update("UPDATE anomaly SET status = 'CLEARED', cleared_at = ? WHERE id = ?", Timestamp.from(now), row.get("id"));
                after.add(() -> ports.clearAlert("anomaly|" + fp));
            }
        });
        for (Runnable r : after) {
            try {
                r.run();
            } catch (RuntimeException e) {
                log.warn("anomaly side effect failed: {}", e.getMessage());
            }
        }
        return touched;
    }

    private static AlertSignal alert(AnomalyOut a, MonitorableDevice d, String severity) {
        String name = d == null ? a.deviceId().toString() : d.name();
        String method = switch (a.method()) {
            case "ISOLATION_FOREST" -> "Isolation Forest";
            case "ZSCORE" -> "Z-score";
            case "EWMA" -> "EWMA band";
            case "AVAILABILITY_CHANGE" -> "Availability change";
            default -> "Threshold";
        };
        return new AlertSignal("anomaly|" + a.fingerprint(), "ANOMALY", severity, method + " anomaly — " + name + " " + a.metricKey(), a.explanation(),
                a.deviceId(), name, a.interfaceId(), a.metricKey(), a.observedValue(), a.expectedHigh(), null, null, false,
                a.source() == null ? "REAL" : a.source());
    }

    static String maxSeverity(String a, String b) {
        return SEVERITY_ORDER.indexOf(a) >= SEVERITY_ORDER.indexOf(b) ? a : b;
    }

    private static String key(UUID device, UUID iface, String metric) {
        return device + "|" + Objects.toString(iface, "-") + "|" + metric;
    }
}
