package com.netguardian.analytics.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Read-only reporting over the other services' schemas (role analytics_svc, see infra/postgres/init).
 * Every number is computed from stored checks, samples and incidents — nothing is estimated.
 */
@Service
public class AnalyticsService {

    public record Query(Instant from, Instant to, List<UUID> deviceIds, String environment) {
        MapSqlParameterSource params() {
            return new MapSqlParameterSource().addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to))
                    .addValue("ids", deviceIds == null || deviceIds.isEmpty() ? null : deviceIds).addValue("env", environment);
        }

        /** SQL predicate on an inventory.network_device alias {@code d}. */
        String deviceFilter() {
            return (deviceIds == null || deviceIds.isEmpty() ? "" : " AND d.id IN (:ids)") + (environment == null ? "" : " AND d.environment = :env");
        }
    }

    public record Point(Instant ts, Double value) { }

    public record Series(String metricKey, String unit, String source, String resolution, String deviceId, String label, List<Point> points) { }

    public record AvailabilityRow(UUID deviceId, String deviceName, String type, double availabilityPct, long downtimeMinutes, long outages,
                                  Double avgRttMs, Double avgLossPct) { }

    public record UptimeSummary(double networkAvailabilityPct, long totalDowntimeMinutes, long outages, List<Point> series) { }

    public record InterfaceUtilizationRow(UUID interfaceId, String deviceName, String name, double avgPct, double p95Pct, double maxPct) { }

    public record Stat(double avg, double p95, double max) { }

    public record DeviceComparisonRow(UUID deviceId, String name, Map<String, Stat> metrics) { }

    public record IncidentAnalytics(List<Point> frequency, Map<String, Long> bySeverity, List<Map<String, Object>> byDevice, long mttrMinutes, long mttaMinutes) { }

    public record PeriodComparison(Series current, Series previous, double deltaPct) { }

    private static final long[] STEPS_S = {60, 300, 900, 1800, 3600, 3 * 3600, 6 * 3600, 12 * 3600, 86400};

    private final NamedParameterJdbcTemplate jdbc;

    public AnalyticsService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static long step(Duration span, int target) {
        for (long s : STEPS_S) if (span.getSeconds() / s <= target) return s;
        return 86400;
    }

    // ------------------------------------------------------------------ availability
    /**
     * Per device: share of successful ICMP checks, downtime ≈ failed checks × their interval share of the range,
     * outages = number of transitions into DOWN in the range.
     */
    public List<AvailabilityRow> availability(Query q) {
        return jdbc.query("""
                SELECT d.id, d.name, d.device_type,
                       c.total, c.ok, c.avg_rtt, c.avg_loss,
                       (SELECT count(*) FROM monitoring.device_status_transition t
                         WHERE t.device_id = d.id AND t.to_status = 'DOWN' AND t.occurred_at >= :f AND t.occurred_at < :t) AS outages
                FROM inventory.network_device d
                JOIN (SELECT device_id, count(*) AS total, count(*) FILTER (WHERE success) AS ok,
                             avg(rtt_avg_ms) FILTER (WHERE success) AS avg_rtt,
                             avg(packet_loss_pct) FILTER (WHERE success) AS avg_loss
                      FROM monitoring.monitoring_check
                      WHERE check_type = 'ICMP' AND started_at >= :f AND started_at < :t
                      GROUP BY device_id) c ON c.device_id = d.id
                WHERE true""" + q.deviceFilter() + " ORDER BY c.ok::float / c.total ASC, d.name", q.params(), (rs, n) -> {
            long total = rs.getLong("total");
            long ok = rs.getLong("ok");
            double pct = total == 0 ? 100 : 100.0 * ok / total;
            long rangeMinutes = Duration.between(q.from(), q.to()).toMinutes();
            return new AvailabilityRow(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("device_type"), round(pct, 3),
                    Math.round(rangeMinutes * (100 - pct) / 100), rs.getLong("outages"),
                    nullableRound(dbl(rs, "avg_rtt"), 3), nullableRound(dbl(rs, "avg_loss"), 3));
        });
    }

    public UptimeSummary uptimeSummary(Query q) {
        List<AvailabilityRow> rows = availability(q);
        double net = rows.stream().mapToDouble(AvailabilityRow::availabilityPct).average().orElse(Double.NaN);
        long stepS = step(Duration.between(q.from(), q.to()), 120);
        List<Point> series = jdbc.query("""
                SELECT bucket, avg(pct) AS v FROM (
                  SELECT c.device_id, date_bin(CAST(:step AS interval), c.started_at, TIMESTAMPTZ '2000-01-01') AS bucket,
                         100.0 * avg(CASE WHEN c.success THEN 1 ELSE 0 END) AS pct
                  FROM monitoring.monitoring_check c JOIN inventory.network_device d ON d.id = c.device_id
                  WHERE c.check_type = 'ICMP' AND c.started_at >= :f AND c.started_at < :t""" + q.deviceFilter() + " " + """
                  GROUP BY c.device_id, bucket) x GROUP BY bucket ORDER BY bucket""",
                q.params().addValue("step", stepS + " seconds"), (rs, n) -> new Point(rs.getTimestamp("bucket").toInstant(), round(rs.getDouble("v"), 3)));
        return new UptimeSummary(Double.isNaN(net) ? 0 : round(net, 3), rows.stream().mapToLong(AvailabilityRow::downtimeMinutes).sum(),
                rows.stream().mapToLong(AvailabilityRow::outages).sum(), series);
    }

    // ------------------------------------------------------------------ time series
    /** One series per device for a device-level metric (latency, loss, cpu…). Without a device selection: the 6 busiest. */
    public List<Series> deviceSeries(Query q, String key, int limit) {
        List<Map<String, Object>> devices = jdbc.queryForList("""
                SELECT d.id, d.name, m.id AS metric_id, m.source, m.unit FROM inventory.network_device d
                JOIN monitoring.metric m ON m.device_id = d.id AND m.interface_id IS NULL AND m.metric_key = :k
                WHERE true""" + q.deviceFilter() + " ORDER BY d.name LIMIT :lim", q.params().addValue("k", key).addValue("lim", limit));
        return devices.stream().map(d -> series(q, List.of(((Number) d.get("metric_id")).longValue()), key, (String) d.get("unit"),
                (String) d.get("source"), d.get("id").toString(), (String) d.get("name"), "avg")).toList();
    }

    /** Per device: inbound and outbound throughput summed over its interfaces. */
    public List<Series> bandwidth(Query q, int limit) {
        List<Map<String, Object>> devices = jdbc.queryForList("""
                SELECT d.id, d.name, max(m.source) AS source FROM inventory.network_device d
                JOIN monitoring.metric m ON m.device_id = d.id AND m.metric_key = 'if.in_bps'
                WHERE true""" + q.deviceFilter() + " GROUP BY d.id, d.name ORDER BY d.name LIMIT :lim", q.params().addValue("lim", limit));
        List<Series> out = new ArrayList<>();
        for (Map<String, Object> d : devices) {
            for (String key : List.of("if.in_bps", "if.out_bps")) {
                List<Long> ids = jdbc.queryForList("SELECT id FROM monitoring.metric WHERE device_id = :d AND metric_key = :k",
                        Map.of("d", d.get("id"), "k", key), Long.class);
                out.add(series(q, ids, key, "bps", (String) d.get("source"), d.get("id").toString(),
                        d.get("name") + (key.equals("if.in_bps") ? " in" : " out"), "sum"));
            }
        }
        return out;
    }

    private Series series(Query q, List<Long> metricIds, String key, String unit, String source, String deviceId, String label, String combine) {
        Duration span = Duration.between(q.from(), q.to());
        long stepS = step(span, 120);
        boolean raw = span.compareTo(Duration.ofDays(2)) <= 0;
        String resolution = raw ? "raw" : span.compareTo(Duration.ofDays(30)) <= 0 ? "5m" : "1h";
        String inner = raw
                ? "SELECT h.metric_id, date_bin(CAST(:step AS interval), h.ts, TIMESTAMPTZ '2000-01-01') AS bucket, avg(h.value) AS v "
                  + "FROM monitoring.metric_history h WHERE h.metric_id IN (:mids) AND h.ts >= :f AND h.ts < :t GROUP BY h.metric_id, bucket"
                : "SELECT h.metric_id, date_bin(CAST(:step AS interval), h.bucket_start, TIMESTAMPTZ '2000-01-01') AS bucket, avg(h.avg_value) AS v "
                  + "FROM monitoring.metric_rollup h WHERE h.resolution = '" + resolution + "' AND h.metric_id IN (:mids) "
                  + "AND h.bucket_start >= :f AND h.bucket_start < :t GROUP BY h.metric_id, bucket";
        List<Point> points = metricIds.isEmpty() ? List.of() : jdbc.query(
                "SELECT bucket, " + ("sum".equals(combine) ? "sum(v)" : "avg(v)") + " AS v FROM (" + inner + ") x GROUP BY bucket ORDER BY bucket",
                q.params().addValue("mids", metricIds).addValue("step", stepS + " seconds"),
                (rs, n) -> new Point(rs.getTimestamp("bucket").toInstant(), round(rs.getDouble("v"), 3)));
        return new Series(key, unit, source, resolution, deviceId, label, points);
    }

    public List<InterfaceUtilizationRow> interfaceUtilization(Query q) {
        return jdbc.query("""
                SELECT i.id, d.name AS device_name, i.name, avg(h.value) AS avg_v,
                       percentile_cont(0.95) WITHIN GROUP (ORDER BY h.value) AS p95, max(h.value) AS max_v
                FROM monitoring.metric m
                JOIN monitoring.metric_history h ON h.metric_id = m.id AND h.ts >= :f AND h.ts < :t
                JOIN inventory.device_interface i ON i.id = m.interface_id
                JOIN inventory.network_device d ON d.id = i.device_id
                WHERE m.metric_key = 'if.util_in_pct'""" + q.deviceFilter() + " " + """
                GROUP BY i.id, d.name, i.name ORDER BY p95 DESC LIMIT 25""", q.params(),
                (rs, n) -> new InterfaceUtilizationRow(rs.getObject("id", UUID.class), rs.getString("device_name"), rs.getString("name"),
                        round(rs.getDouble("avg_v"), 2), round(rs.getDouble("p95"), 2), round(rs.getDouble("max_v"), 2)));
    }

    public List<DeviceComparisonRow> deviceComparison(Query q) {
        Map<UUID, DeviceComparisonRow> rows = new LinkedHashMap<>();
        jdbc.query("""
                SELECT d.id, d.name, m.metric_key, avg(h.value) AS avg_v, percentile_cont(0.95) WITHIN GROUP (ORDER BY h.value) AS p95, max(h.value) AS max_v
                FROM inventory.network_device d
                JOIN monitoring.metric m ON m.device_id = d.id AND m.interface_id IS NULL
                     AND m.metric_key IN ('icmp.rtt_avg_ms', 'icmp.loss_pct', 'cpu.util_pct', 'mem.util_pct')
                JOIN monitoring.metric_history h ON h.metric_id = m.id AND h.ts >= :f AND h.ts < :t
                WHERE true""" + q.deviceFilter() + " GROUP BY d.id, d.name, m.metric_key ORDER BY d.name", q.params(), rs -> {
            UUID id = rs.getObject("id", UUID.class);
            rows.computeIfAbsent(id, k -> {
                try { return new DeviceComparisonRow(id, rs.getString("name"), new LinkedHashMap<>()); } catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
            }).metrics().put(rs.getString("metric_key"), new Stat(round(rs.getDouble("avg_v"), 3), round(rs.getDouble("p95"), 3), round(rs.getDouble("max_v"), 3)));
        });
        return List.copyOf(rows.values()).subList(0, Math.min(rows.size(), q.deviceIds() == null || q.deviceIds().isEmpty() ? 6 : rows.size()));
    }

    // ------------------------------------------------------------------ incidents
    public IncidentAnalytics incidents(Query q) {
        var p = q.params();
        String devFilter = q.deviceIds() == null || q.deviceIds().isEmpty() ? "" : " AND i.device_id IN (:ids)";
        List<Point> freq = jdbc.query("""
                SELECT day, count(i.id) AS n FROM generate_series(date_trunc('day', CAST(:f AS timestamptz)), CAST(:t AS timestamptz), interval '1 day') day
                LEFT JOIN incident.incident i ON date_trunc('day', i.opened_at) = day""" + devFilter + " " + """
                GROUP BY day ORDER BY day""", p, (rs, n) -> new Point(rs.getTimestamp("day").toInstant(), (double) rs.getLong("n")));
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        for (String s : List.of("CRITICAL", "HIGH", "WARNING", "INFO")) bySeverity.put(s, 0L);
        jdbc.query("SELECT severity, count(*) AS n FROM incident.incident i WHERE opened_at >= :f AND opened_at < :t" + devFilter + " GROUP BY severity", p,
                rs -> { bySeverity.put(rs.getString("severity"), rs.getLong("n")); });
        List<Map<String, Object>> byDevice = jdbc.queryForList("""
                SELECT coalesce(i.device_name, '(no device)') AS "deviceName", count(*) AS count FROM incident.incident i
                WHERE opened_at >= :f AND opened_at < :t""" + devFilter + " GROUP BY 1 ORDER BY 2 DESC LIMIT 10", p);
        Map<String, Object> times = jdbc.queryForMap("""
                SELECT coalesce(avg(extract(epoch FROM resolved_at - opened_at)) / 60, 0) AS mttr,
                       coalesce(avg(extract(epoch FROM acknowledged_at - opened_at)) / 60, 0) AS mtta
                FROM incident.incident i WHERE opened_at >= :f AND opened_at < :t""" + devFilter, p);
        return new IncidentAnalytics(freq, bySeverity, byDevice, Math.round(((Number) times.get("mttr")).doubleValue()),
                Math.round(((Number) times.get("mtta")).doubleValue()));
    }

    // ------------------------------------------------------------------ comparison
    public PeriodComparison compare(String metric, Instant from, Instant to, Instant compareFrom, Instant compareTo, String environment) {
        Series cur = networkSeries(metric, new Query(from, to, null, environment));
        Series prev = networkSeries(metric, new Query(compareFrom, compareTo, null, environment));
        double a = cur.points().stream().filter(x -> x.value() != null).mapToDouble(Point::value).average().orElse(0);
        double b = prev.points().stream().filter(x -> x.value() != null).mapToDouble(Point::value).average().orElse(0);
        return new PeriodComparison(cur, prev, b == 0 ? 0 : round((a - b) / b * 100, 1));
    }

    private Series networkSeries(String metric, Query q) {
        if ("availability_pct".equals(metric)) {
            return new Series(metric, "%", "REAL", "raw", "network", "Availability", uptimeSummary(q).series());
        }
        boolean iface = metric.startsWith("if.");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT m.id, m.source FROM monitoring.metric m JOIN inventory.network_device d ON d.id = m.device_id "
                + "WHERE m.metric_key = :k AND m.interface_id IS " + (iface ? "NOT NULL" : "NULL")
                + (iface ? " AND d.device_type IN ('FIREWALL', 'ROUTER')" : "") + q.deviceFilter(), q.params().addValue("k", metric));
        List<Long> ids = rows.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
        String source = rows.stream().anyMatch(r -> "SIMULATED".equals(r.get("source"))) ? "SIMULATED" : "REAL";
        return series(q, ids, metric, "", source, "network", metric, iface ? "sum" : "avg");
    }

    // ------------------------------------------------------------------ helpers
    private static double round(double v, int d) {
        double f = Math.pow(10, d);
        return Math.round(v * f) / f;
    }

    private static Double nullableRound(Double v, int d) {
        return v == null ? null : round(v, d);
    }

    /** Nullable numeric column → Double (PostgreSQL numeric is returned as BigDecimal). */
    static Double dbl(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Object v = rs.getObject(col);
        return v == null ? null : ((Number) v).doubleValue();
    }
}
