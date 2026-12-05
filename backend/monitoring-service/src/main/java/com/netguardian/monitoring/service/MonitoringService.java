package com.netguardian.monitoring.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.web.ApiException;
import com.netguardian.monitoring.config.MonitoringConfiguration.Siblings;
import com.netguardian.monitoring.web.Dtos.Anomaly;
import com.netguardian.monitoring.web.Dtos.CollectorHealth;
import com.netguardian.monitoring.web.Dtos.DeviceMetricsSummary;
import com.netguardian.monitoring.web.Dtos.DeviceMonitoringState;
import com.netguardian.monitoring.web.Dtos.InterfaceEvent;
import com.netguardian.monitoring.web.Dtos.Kpi;
import com.netguardian.monitoring.web.Dtos.MonitoringCheck;
import com.netguardian.monitoring.web.Dtos.MonitoringConfig;
import com.netguardian.monitoring.web.Dtos.MonitoringRule;
import com.netguardian.monitoring.web.Dtos.OverviewKpis;
import com.netguardian.monitoring.web.Dtos.RuleRequest;
import com.netguardian.monitoring.web.Dtos.SiblingDevice;
import com.netguardian.monitoring.web.Dtos.StatusTransition;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MonitoringService {

    private final NamedParameterJdbcTemplate jdbc;
    private final MetricStore metrics;
    private final Siblings siblings;
    private final AuditService audit;
    private final Clock clock;

    public MonitoringService(NamedParameterJdbcTemplate jdbc, MetricStore metrics, Siblings siblings, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.siblings = siblings;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ configuration
    public MonitoringConfig config(UUID deviceId) {
        List<MonitoringConfig> rows = jdbc.query("SELECT * FROM monitoring_configuration WHERE device_id = :d", Map.of("d", deviceId), (rs, n) ->
                new MonitoringConfig(rs.getBoolean("icmp_enabled"), rs.getInt("icmp_interval_s"), rs.getInt("icmp_timeout_ms"), rs.getInt("icmp_packet_count"),
                        rs.getBoolean("snmp_enabled"), rs.getInt("snmp_interval_s"), rs.getInt("snmp_timeout_ms"), rs.getInt("snmp_retries"),
                        rs.getInt("failure_threshold"), rs.getInt("recovery_threshold"), rs.getDouble("latency_warning_ms"), rs.getDouble("loss_warning_pct"),
                        rs.getInt("version")));
        return rows.isEmpty() ? withVersion(MonitoringConfig.defaults(), 0) : rows.get(0);
    }

    /** Optimistic locking on the version the client loaded (0 = defaults, never saved). */
    @Transactional
    public MonitoringConfig updateConfig(UUID deviceId, MonitoringConfig c) {
        var p = new MapSqlParameterSource().addValue("id", UUID.randomUUID()).addValue("d", deviceId).addValue("ie", c.icmpEnabled())
                .addValue("ii", c.icmpIntervalS()).addValue("it", c.icmpTimeoutMs()).addValue("ip", c.icmpPacketCount()).addValue("se", c.snmpEnabled())
                .addValue("si", c.snmpIntervalS()).addValue("st", c.snmpTimeoutMs()).addValue("sr", c.snmpRetries()).addValue("ft", c.failureThreshold())
                .addValue("rt", c.recoveryThreshold()).addValue("lw", c.latencyWarningMs()).addValue("lo", c.lossWarningPct()).addValue("v", c.version());
        int updated = jdbc.update("""
                UPDATE monitoring_configuration SET icmp_enabled = :ie, icmp_interval_s = :ii, icmp_timeout_ms = :it, icmp_packet_count = :ip,
                  snmp_enabled = :se, snmp_interval_s = :si, snmp_timeout_ms = :st, snmp_retries = :sr, failure_threshold = :ft,
                  recovery_threshold = :rt, latency_warning_ms = :lw, loss_warning_pct = :lo, version = version + 1, updated_at = now()
                WHERE device_id = :d AND version = :v""", p);
        if (updated == 0) {
            boolean exists = Boolean.TRUE.equals(jdbc.queryForObject("SELECT count(*) > 0 FROM monitoring_configuration WHERE device_id = :d", p, Boolean.class));
            if (exists || c.version() != 0) throw ApiException.conflict("Configuration changed since you loaded it. Reload and try again.");
            try {
                jdbc.update("""
                        INSERT INTO monitoring_configuration (id, device_id, icmp_enabled, icmp_interval_s, icmp_timeout_ms, icmp_packet_count, snmp_enabled,
                          snmp_interval_s, snmp_timeout_ms, snmp_retries, failure_threshold, recovery_threshold, latency_warning_ms, loss_warning_pct, version)
                        VALUES (:id, :d, :ie, :ii, :it, :ip, :se, :si, :st, :sr, :ft, :rt, :lw, :lo, 1)""", p);
            } catch (DuplicateKeyException e) {
                throw ApiException.conflict("Configuration changed since you loaded it. Reload and try again.");
            }
        }
        audit.record("MONITORING_CONFIG_UPDATED", "MonitoringConfiguration", deviceId.toString());
        return config(deviceId);
    }

    // ------------------------------------------------------------------ state, checks, transitions
    public DeviceMonitoringState state(UUID deviceId) {
        Instant now = clock.instant();
        Double avail = metrics.availabilityByDevice(List.of(deviceId), now.minus(Duration.ofHours(24)), now).get(deviceId);
        List<DeviceMonitoringState> rows = jdbc.query("SELECT * FROM device_monitoring_state WHERE device_id = :d", Map.of("d", deviceId),
                (rs, n) -> mapState(rs, avail));
        return rows.isEmpty() ? new DeviceMonitoringState(deviceId, "UNKNOWN", 0, 0, null, null, null, null, null, avail) : rows.get(0);
    }

    public List<DeviceMonitoringState> states() {
        Instant now = clock.instant();
        Map<UUID, Double> avail = metrics.availabilityByDevice(null, now.minus(Duration.ofHours(24)), now);
        return jdbc.query("SELECT * FROM device_monitoring_state ORDER BY device_id", Map.of(),
                (rs, n) -> mapState(rs, avail.get(rs.getObject("device_id", UUID.class))));
    }

    private static DeviceMonitoringState mapState(ResultSet rs, Double avail) throws SQLException {
        return new DeviceMonitoringState(rs.getObject("device_id", UUID.class), rs.getString("status"), rs.getInt("consecutive_failures"),
                rs.getInt("consecutive_successes"), ts(rs, "last_check_at"), ts(rs, "last_success_at"), ts(rs, "last_status_change_at"),
                dbl(rs, "last_rtt_ms"), dbl(rs, "last_loss_pct"), avail);
    }

    public List<MonitoringCheck> checks(UUID deviceId, String type, Instant from, Instant to, int limit) {
        var p = new MapSqlParameterSource().addValue("d", deviceId).addValue("type", type == null ? "ICMP" : type)
                .addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to)).addValue("lim", Math.min(Math.max(limit, 1), 500));
        return jdbc.query("""
                SELECT * FROM monitoring_check WHERE device_id = :d AND check_type = :type AND started_at >= :f AND started_at < :t
                ORDER BY started_at DESC LIMIT :lim""", p, (rs, n) -> new MonitoringCheck(rs.getLong("id"), rs.getObject("device_id", UUID.class),
                rs.getString("check_type"), ts(rs, "started_at"), rs.getInt("duration_ms"), rs.getBoolean("success"),
                rs.getObject("packets_sent", Integer.class), rs.getObject("packets_received", Integer.class),
                dbl(rs, "packet_loss_pct"), dbl(rs, "rtt_min_ms"), dbl(rs, "rtt_avg_ms"),
                dbl(rs, "rtt_max_ms"), rs.getString("error_code"), rs.getString("error_message"), rs.getString("source")));
    }

    public List<StatusTransition> transitions(UUID deviceId, Instant from, Instant to, Set<UUID> restrictTo) {
        Map<UUID, String> names = deviceNames();
        var p = new MapSqlParameterSource().addValue("d", deviceId).addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to));
        return jdbc.query("SELECT * FROM device_status_transition WHERE occurred_at >= :f AND occurred_at < :t"
                        + (deviceId == null ? "" : " AND device_id = :d") + " ORDER BY occurred_at DESC LIMIT 500", p,
                (rs, n) -> new StatusTransition(rs.getObject("device_id", UUID.class), names.get(rs.getObject("device_id", UUID.class)),
                        rs.getString("from_status"), rs.getString("to_status"), rs.getString("reason"), ts(rs, "occurred_at")))
                .stream().filter(t -> restrictTo == null || restrictTo.contains(t.deviceId())).toList();
    }

    public List<InterfaceEvent> interfaceEvents(UUID interfaceId) {
        return jdbc.query("SELECT * FROM interface_status_event WHERE interface_id = :i ORDER BY occurred_at DESC LIMIT 200", Map.of("i", interfaceId),
                (rs, n) -> new InterfaceEvent(interfaceId, rs.getString("admin_status"), rs.getString("oper_status"), ts(rs, "occurred_at")));
    }

    // ------------------------------------------------------------------ rules
    public List<MonitoringRule> rules() {
        return jdbc.query("SELECT * FROM monitoring_rule ORDER BY name", Map.of(), (rs, n) -> new MonitoringRule(rs.getObject("id", UUID.class),
                rs.getString("name"), rs.getString("metric_key"), rs.getString("comparator"), rs.getDouble("threshold"), rs.getInt("sustain_s"),
                rs.getString("severity"), rs.getString("device_type"), rs.getObject("device_id", UUID.class), rs.getBoolean("auto_incident"),
                rs.getBoolean("enabled")));
    }

    @Transactional
    public MonitoringRule saveRule(UUID id, RuleRequest r) {
        if (!MetricStore.UNITS.containsKey(r.metricKey())) throw ApiException.badRequest("Unknown metric.", "metricKey", "Not a collected metric");
        UUID ruleId = id == null ? UUID.randomUUID() : id;
        var p = new MapSqlParameterSource().addValue("id", ruleId).addValue("n", r.name().trim()).addValue("k", r.metricKey()).addValue("c", r.comparator())
                .addValue("th", r.threshold()).addValue("s", r.sustainS()).addValue("sev", r.severity()).addValue("dt", r.deviceType())
                .addValue("d", r.deviceId()).addValue("ai", r.autoIncident()).addValue("e", r.enabled());
        try {
            if (id == null) {
                jdbc.update("""
                        INSERT INTO monitoring_rule (id, name, metric_key, comparator, threshold, sustain_s, severity, device_type, device_id, auto_incident, enabled)
                        VALUES (:id, :n, :k, :c, :th, :s, :sev, :dt, :d, :ai, :e)""", p);
            } else if (jdbc.update("""
                    UPDATE monitoring_rule SET name = :n, metric_key = :k, comparator = :c, threshold = :th, sustain_s = :s, severity = :sev,
                      device_type = :dt, device_id = :d, auto_incident = :ai, enabled = :e, updated_at = now() WHERE id = :id""", p) == 0) {
                throw ApiException.notFound("Rule");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("Rule name already used.", "name", "Already used");
        }
        audit.record(id == null ? "RULE_CREATED" : "RULE_UPDATED", "MonitoringRule", r.name());
        return rules().stream().filter(x -> x.id().equals(ruleId)).findFirst().orElseThrow();
    }

    @Transactional
    public void deleteRule(UUID id) {
        if (jdbc.update("DELETE FROM monitoring_rule WHERE id = :id", Map.of("id", id)) == 0) throw ApiException.notFound("Rule");
        audit.record("RULE_DELETED", "MonitoringRule", id.toString());
    }

    // ------------------------------------------------------------------ anomalies (detection itself arrives in phase 5)
    public List<Anomaly> anomalies(UUID deviceId, String status, String severity, Instant from, Set<UUID> restrictTo) {
        Map<UUID, String> names = deviceNames();
        var p = new MapSqlParameterSource().addValue("d", deviceId).addValue("st", status).addValue("sev", severity).addValue("f", Timestamp.from(from));
        String sql = "SELECT * FROM anomaly WHERE (status = 'ACTIVE' OR last_detected_at >= :f)"
                + (deviceId == null ? "" : " AND device_id = :d") + (status == null ? "" : " AND status = :st")
                + (severity == null ? "" : " AND severity = :sev") + " ORDER BY last_detected_at DESC LIMIT 200";
        return jdbc.query(sql, p, (rs, n) -> new Anomaly(rs.getObject("id", UUID.class), rs.getObject("device_id", UUID.class),
                        names.getOrDefault(rs.getObject("device_id", UUID.class), "unknown device"), rs.getObject("interface_id", UUID.class),
                        rs.getString("metric_key"), rs.getString("method"), rs.getDouble("observed_value"), dbl(rs, "baseline_value"),
                        dbl(rs, "expected_low"), dbl(rs, "expected_high"), dbl(rs, "score"),
                        rs.getString("severity"), rs.getString("explanation"), rs.getString("status"), ts(rs, "first_detected_at"),
                        ts(rs, "last_detected_at"), rs.getInt("occurrence_count"), rs.getObject("alert_id", UUID.class), rs.getString("source")))
                .stream().filter(a -> restrictTo == null || restrictTo.contains(a.deviceId())).toList();
    }

    // ------------------------------------------------------------------ overview & health
    public OverviewKpis overview(Instant from, Instant to, String environment) {
        List<SiblingDevice> all = siblings.devices().orElseThrow(() ->
                new ApiException(HttpStatus.BAD_GATEWAY, "Dependency unavailable", "device-service could not be reached."));
        List<SiblingDevice> devices = all.stream().filter(d -> environment == null || environment.equals(d.environment())).toList();
        Set<UUID> ids = devices.stream().map(SiblingDevice::id).collect(Collectors.toSet());
        Duration span = Duration.between(from, to);
        Instant prevFrom = from.minus(span);

        Map<String, Long> now = countStatuses(devices, d -> d.monitoringEnabled() ? d.status() : "UNKNOWN");
        Map<UUID, String> before = statusAt(ids, from);
        Map<String, Long> prev = countStatuses(devices.stream().filter(d -> d.createdAt() == null || !d.createdAt().isAfter(from)).toList(),
                d -> before.getOrDefault(d.id(), "UNKNOWN"));

        OptionalDouble availNow = metrics.availabilityByDevice(ids, from, to).values().stream().mapToDouble(Double::doubleValue).average();
        OptionalDouble availPrev = metrics.availabilityByDevice(ids, prevFrom, from).values().stream().mapToDouble(Double::doubleValue).average();

        var inc = siblings.incidentSummary(from).orElseThrow(() ->
                new ApiException(HttpStatus.BAD_GATEWAY, "Dependency unavailable", "incident-service could not be reached."));
        long totalPrev = devices.stream().filter(d -> d.createdAt() == null || !d.createdAt().isAfter(from)).count();
        double avail = availNow.orElse(Double.NaN);
        return new OverviewKpis(Map.of("from", from, "to", to),
                new Kpi(devices.size(), (double) totalPrev, "neutral"),
                new Kpi(now.get("UP"), (double) prev.get("UP"), "good"),
                new Kpi(now.get("DOWN"), (double) prev.get("DOWN"), now.get("DOWN") > 0 ? "critical" : "good"),
                new Kpi(now.get("WARNING"), (double) prev.get("WARNING"), now.get("WARNING") > 0 ? "warning" : "good"),
                new Kpi(inc.openIncidents(), (double) inc.openIncidentsAt(), inc.openIncidents() == 0 ? "good" : inc.criticalOpen() ? "critical" : "warning"),
                new Kpi(availNow.isPresent() ? round(avail, 3) : 0, availPrev.isPresent() ? round(availPrev.getAsDouble(), 3) : null,
                        availNow.isEmpty() ? "neutral" : avail >= 99.5 ? "good" : avail >= 98 ? "warning" : "critical"),
                now, inc.alertsBySeverity(), metrics.dataSources());
    }

    /** Latest known status per device at instant t, from the transition log. */
    Map<UUID, String> statusAt(Set<UUID> ids, Instant t) {
        if (ids.isEmpty()) return Map.of();
        Map<UUID, String> out = new HashMap<>();
        jdbc.query("SELECT DISTINCT ON (device_id) device_id, to_status FROM device_status_transition WHERE occurred_at <= :t AND device_id IN (:ids) "
                + "ORDER BY device_id, occurred_at DESC", new MapSqlParameterSource().addValue("t", Timestamp.from(t)).addValue("ids", ids),
                rs -> { out.put(rs.getObject("device_id", UUID.class), rs.getString("to_status")); });
        return out;
    }

    private static Map<String, Long> countStatuses(List<SiblingDevice> devices, Function<SiblingDevice, String> status) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String s : List.of("UP", "DOWN", "WARNING", "UNKNOWN")) m.put(s, 0L);
        devices.forEach(d -> m.merge(status.apply(d), 1L, Long::sum));
        return m;
    }

    /** Honest health: "down" until the polling engine has produced recent checks (phase 4). */
    public CollectorHealth health() {
        Timestamp last = jdbc.queryForObject("SELECT max(started_at) FROM monitoring_check", Map.of(), Timestamp.class);
        Long polled = jdbc.queryForObject("SELECT count(DISTINCT device_id) FROM monitoring_check WHERE started_at > now() - interval '10 minutes'", Map.of(), Long.class);
        Instant lastPoll = last == null ? null : last.toInstant();
        String status = lastPoll == null ? "down" : lastPoll.isAfter(clock.instant().minus(Duration.ofMinutes(3))) ? "ok" : "degraded";
        return new CollectorHealth(status, "live", lastPoll, polled == null ? 0 : polled);
    }

    // ------------------------------------------------------------------ internal
    public List<DeviceMetricsSummary> summary() {
        Instant now = clock.instant();
        Map<UUID, Double> cpu = metrics.latestDeviceValue("cpu.util_pct");
        Map<UUID, Double> avail = metrics.availabilityByDevice(null, now.minus(Duration.ofHours(24)), now);
        Set<UUID> ids = new java.util.HashSet<>(cpu.keySet());
        ids.addAll(avail.keySet());
        return ids.stream().map(id -> new DeviceMetricsSummary(id, cpu.get(id), avail.get(id) == null ? null : round(avail.get(id), 2))).toList();
    }

    public Map<UUID, String> deviceNames() {
        return siblings.devices().map(l -> l.stream().collect(Collectors.toMap(SiblingDevice::id, SiblingDevice::name, (a, b) -> a))).orElse(Map.of());
    }

    public Set<UUID> deviceIdsIn(String environment) {
        if (environment == null) return null;
        return siblings.devices().map(l -> l.stream().filter(d -> environment.equals(d.environment())).map(SiblingDevice::id).collect(Collectors.toSet()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_GATEWAY, "Dependency unavailable", "device-service could not be reached."));
    }

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    private static MonitoringConfig withVersion(MonitoringConfig c, int v) {
        return new MonitoringConfig(c.icmpEnabled(), c.icmpIntervalS(), c.icmpTimeoutMs(), c.icmpPacketCount(), c.snmpEnabled(), c.snmpIntervalS(),
                c.snmpTimeoutMs(), c.snmpRetries(), c.failureThreshold(), c.recoveryThreshold(), c.latencyWarningMs(), c.lossWarningPct(), v);
    }

    /** Nullable numeric column → Double (PostgreSQL numeric is returned as BigDecimal). */
    static Double dbl(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Object v = rs.getObject(col);
        return v == null ? null : ((Number) v).doubleValue();
    }
}
