package com.netguardian.monitoring.service;

import com.netguardian.monitoring.web.Dtos.Point;
import com.netguardian.monitoring.web.Dtos.Series;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Time-series storage on PostgreSQL (V1/V2 monitoring migrations).
 * Reads pick the cheapest table able to answer the span: raw history (≤ 2 days), 5-minute rollups (≤ 30 days),
 * else 1-hour rollups — then bucket with date_bin so a chart always gets ~160 evenly spaced points.
 */
@Repository
public class MetricStore {

    public static final Map<String, String> UNITS = Map.ofEntries(
            Map.entry("icmp.reachable", "bool"), Map.entry("icmp.rtt_avg_ms", "ms"), Map.entry("icmp.rtt_max_ms", "ms"),
            Map.entry("icmp.loss_pct", "%"), Map.entry("sys.uptime_s", "s"), Map.entry("cpu.util_pct", "%"), Map.entry("mem.util_pct", "%"),
            Map.entry("if.in_bps", "bps"), Map.entry("if.out_bps", "bps"), Map.entry("if.util_in_pct", "%"), Map.entry("if.util_out_pct", "%"),
            Map.entry("if.in_errors", "err/s"), Map.entry("if.out_errors", "err/s"), Map.entry("if.in_discards", "pkt/s"),
            Map.entry("if.out_discards", "pkt/s"), Map.entry("availability_pct", "%"));

    private static final long[] STEPS_S = {60, 300, 900, 1800, 3600, 3 * 3600, 6 * 3600, 12 * 3600, 86400};

    private final NamedParameterJdbcTemplate jdbc;

    public MetricStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ resolution helpers (pure)
    public static long stepSeconds(Duration span, int targetPoints) {
        for (long s : STEPS_S) if (span.getSeconds() / s <= targetPoints) return s;
        return 86400;
    }

    public static String sourceTable(Duration span) {
        if (span.compareTo(Duration.ofDays(2)) <= 0) return "raw";
        if (span.compareTo(Duration.ofDays(30)) <= 0) return "5m";
        return "1h";
    }

    // ------------------------------------------------------------------ writes (used by the polling pipeline)
    /** Upserts the series and appends one sample. Returns the metric (series) id. */
    @Transactional
    public long record(UUID deviceId, UUID interfaceId, String key, String source, Instant ts, double value) {
        var p = new MapSqlParameterSource().addValue("d", deviceId).addValue("i", interfaceId).addValue("k", key)
                .addValue("u", UNITS.getOrDefault(key, "")).addValue("s", source).addValue("ts", Timestamp.from(ts)).addValue("v", value);
        Long id = jdbc.queryForObject("""
                INSERT INTO metric (device_id, interface_id, metric_key, unit, source, last_value, last_sample_at)
                VALUES (:d, :i, :k, :u, :s, :v, :ts)
                ON CONFLICT (device_id, interface_id, metric_key, source)
                DO UPDATE SET last_value = CASE WHEN metric.last_sample_at IS NULL OR metric.last_sample_at <= EXCLUDED.last_sample_at
                                               THEN EXCLUDED.last_value ELSE metric.last_value END,
                              last_sample_at = GREATEST(metric.last_sample_at, EXCLUDED.last_sample_at)
                RETURNING id""", p, Long.class);
        jdbc.update("INSERT INTO metric_history (metric_id, ts, value) VALUES (:id, :ts, :v) ON CONFLICT DO NOTHING", p.addValue("id", id));
        return id;
    }

    // ------------------------------------------------------------------ reads
    /** One series per key for a device (interfaceId null) or an interface. Keys without data return an empty series. */
    public List<Series> series(UUID deviceId, UUID interfaceId, List<String> keys, Instant from, Instant to, int targetPoints) {
        Duration span = Duration.between(from, to);
        long step = stepSeconds(span, targetPoints);
        String table = sourceTable(span);
        List<Series> out = new ArrayList<>();
        for (String key : keys) {
            var p = new MapSqlParameterSource().addValue("d", deviceId).addValue("i", interfaceId).addValue("k", key)
                    .addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to)).addValue("step", step + " seconds");
            String seriesFilter = "m.device_id = :d AND m.metric_key = :k AND " + (interfaceId == null ? "m.interface_id IS NULL" : "m.interface_id = :i");
            List<Map<String, Object>> meta = jdbc.queryForList("SELECT m.id, m.source FROM metric m WHERE " + seriesFilter + " ORDER BY m.source", p);
            List<Point> points = new ArrayList<>();
            String source = meta.isEmpty() ? "REAL" : (String) meta.get(0).get("source");
            if (!meta.isEmpty()) {
                points = jdbc.query(bucketSql(table, "m.id = :mid", false), p.addValue("mid", meta.get(0).get("id")),
                        (rs, n) -> new Point(rs.getTimestamp("bucket").toInstant(), dbl(rs, "avg_v"),
                                dbl(rs, "min_v"), dbl(rs, "max_v")));
            }
            out.add(new Series(key, UNITS.getOrDefault(key, ""), source, table, deviceId == null ? "network" : deviceId.toString(), interfaceId, null, points));
        }
        return out;
    }

    /**
     * Cross-device aggregation per bucket: each series is first averaged within the bucket, then combined with
     * avg / max / sum / p95 across the selected series.
     */
    public List<Point> aggregate(String key, String agg, Collection<UUID> deviceIds, boolean interfaceLevel, Instant from, Instant to, int targetPoints) {
        if (deviceIds != null && deviceIds.isEmpty()) return List.of();
        Duration span = Duration.between(from, to);
        long step = stepSeconds(span, targetPoints);
        String table = sourceTable(span);
        String combine = switch (agg) {
            case "sum" -> "sum(avg_v)";
            case "max" -> "max(avg_v)";
            case "p95" -> "percentile_cont(0.95) WITHIN GROUP (ORDER BY avg_v)";
            default -> "avg(avg_v)";
        };
        String filter = "m.metric_key = :k AND " + (interfaceLevel ? "m.interface_id IS NOT NULL" : "m.interface_id IS NULL")
                + (deviceIds == null ? "" : " AND m.device_id IN (:ids)");
        String sql = "SELECT bucket, " + combine + " AS v FROM (" + bucketSql(table, filter, true) + ") per_series GROUP BY bucket ORDER BY bucket";
        var p = new MapSqlParameterSource().addValue("k", key).addValue("ids", deviceIds).addValue("f", Timestamp.from(from))
                .addValue("t", Timestamp.from(to)).addValue("step", step + " seconds");
        return jdbc.query(sql, p, (rs, n) -> new Point(rs.getTimestamp("bucket").toInstant(), dbl(rs, "v"), null, null));
    }

    /** SIMULATED if any series feeding an aggregate of {@code key} over the selection is simulated, otherwise REAL. */
    public String aggregateSource(String key, Collection<UUID> deviceIds, boolean interfaceLevel) {
        if (deviceIds != null && deviceIds.isEmpty()) return "REAL";
        var p = new MapSqlParameterSource().addValue("k", key).addValue("ids", deviceIds);
        Boolean simulated = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM metric m WHERE m.metric_key = :k AND m.source = 'SIMULATED' AND "
                + (interfaceLevel ? "m.interface_id IS NOT NULL" : "m.interface_id IS NULL")
                + (deviceIds == null ? "" : " AND m.device_id IN (:ids)") + ")", p, Boolean.class);
        return Boolean.TRUE.equals(simulated) ? "SIMULATED" : "REAL";
    }

    /** Share of successful ICMP checks per bucket (0–100), averaged per device then across devices. */
    public List<Point> availabilitySeries(Collection<UUID> deviceIds, Instant from, Instant to, int targetPoints) {
        if (deviceIds != null && deviceIds.isEmpty()) return List.of();
        long step = stepSeconds(Duration.between(from, to), targetPoints);
        var p = new MapSqlParameterSource().addValue("ids", deviceIds).addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to))
                .addValue("step", step + " seconds");
        return jdbc.query("""
                SELECT bucket, avg(per_device) AS v FROM (
                  SELECT device_id, date_bin(CAST(:step AS interval), started_at, TIMESTAMPTZ '2000-01-01') AS bucket,
                         100.0 * avg(CASE WHEN success THEN 1 ELSE 0 END) AS per_device
                  FROM monitoring_check
                  WHERE check_type = 'ICMP' AND started_at >= :f AND started_at < :t""" + (deviceIds == null ? "" : " AND device_id IN (:ids)") + " " + """
                  GROUP BY device_id, bucket) d
                GROUP BY bucket ORDER BY bucket""", p,
                (rs, n) -> new Point(rs.getTimestamp("bucket").toInstant(), rs.getDouble("v"), null, null));
    }

    /** ICMP availability per device over [from, to): device id → percentage. Devices without checks are absent. */
    public Map<UUID, Double> availabilityByDevice(Collection<UUID> deviceIds, Instant from, Instant to) {
        if (deviceIds != null && deviceIds.isEmpty()) return Map.of();
        var p = new MapSqlParameterSource().addValue("ids", deviceIds).addValue("f", Timestamp.from(from)).addValue("t", Timestamp.from(to));
        Map<UUID, Double> out = new LinkedHashMap<>();
        jdbc.query("SELECT device_id, 100.0 * avg(CASE WHEN success THEN 1 ELSE 0 END) AS pct FROM monitoring_check "
                        + "WHERE check_type = 'ICMP' AND started_at >= :f AND started_at < :t" + (deviceIds == null ? "" : " AND device_id IN (:ids)")
                        + " GROUP BY device_id", p,
                rs -> { out.put(rs.getObject("device_id", UUID.class), rs.getDouble("pct")); });
        return out;
    }

    public Map<UUID, Double> latestDeviceValue(String key) {
        Map<UUID, Double> out = new LinkedHashMap<>();
        jdbc.query("SELECT DISTINCT ON (device_id) device_id, last_value FROM metric WHERE metric_key = :k AND interface_id IS NULL "
                        + "ORDER BY device_id, last_sample_at DESC NULLS LAST", Map.of("k", key),
                rs -> { out.put(rs.getObject("device_id", UUID.class), dbl(rs, "last_value")); });
        return out;
    }

    /** interface id → (metric key → last value), plus the most recent sample time and its source. */
    public record InterfaceLatest(Map<String, Double> values, Instant lastSampleAt, String source) { }

    public Map<UUID, InterfaceLatest> latestInterfaceValues(Collection<UUID> interfaceIds) {
        if (interfaceIds.isEmpty()) return Map.of();
        Map<UUID, InterfaceLatest> out = new LinkedHashMap<>();
        jdbc.query("SELECT interface_id, metric_key, last_value, last_sample_at, source FROM metric WHERE interface_id IN (:ids)",
                Map.of("ids", interfaceIds), rs -> {
                    UUID id = rs.getObject("interface_id", UUID.class);
                    Instant ts = rs.getTimestamp("last_sample_at") == null ? null : rs.getTimestamp("last_sample_at").toInstant();
                    String source = rs.getString("source");
                    InterfaceLatest cur = out.computeIfAbsent(id, k -> new InterfaceLatest(new LinkedHashMap<>(), ts, source));
                    cur.values().put(rs.getString("metric_key"), dbl(rs, "last_value"));
                    if (ts != null && (cur.lastSampleAt() == null || ts.isAfter(cur.lastSampleAt()))) {
                        out.put(id, new InterfaceLatest(cur.values(), ts, cur.source()));
                    }
                });
        return out;
    }

    public List<String> dataSources() {
        return jdbc.queryForList("SELECT DISTINCT source FROM metric ORDER BY source", Map.of(), String.class);
    }

    @Transactional
    public void purgeDevice(UUID deviceId) {
        var p = Map.of("d", deviceId);
        jdbc.update("DELETE FROM metric WHERE device_id = :d", p); // cascades to history and rollups
        jdbc.update("DELETE FROM monitoring_check WHERE device_id = :d", p);
        jdbc.update("DELETE FROM device_status_transition WHERE device_id = :d", p);
        jdbc.update("DELETE FROM interface_status_event WHERE device_id = :d", p);
        jdbc.update("DELETE FROM anomaly WHERE device_id = :d", p);
        jdbc.update("DELETE FROM device_monitoring_state WHERE device_id = :d", p);
        jdbc.update("DELETE FROM monitoring_configuration WHERE device_id = :d", p);
    }

    /**
     * Bucketing over raw history or a rollup resolution; {@code filter} restricts the metric rows.
     * {@code perSeries} keeps one row per (series, bucket) for a later cross-series aggregation.
     */
    private static String bucketSql(String table, String filter, boolean perSeries) {
        String group = perSeries ? "GROUP BY m.id, bucket" : "GROUP BY bucket ORDER BY bucket";
        if ("raw".equals(table)) {
            return "SELECT date_bin(CAST(:step AS interval), h.ts, TIMESTAMPTZ '2000-01-01') AS bucket, avg(h.value) AS avg_v, "
                    + "min(h.value) AS min_v, max(h.value) AS max_v FROM metric m JOIN metric_history h ON h.metric_id = m.id "
                    + "WHERE " + filter + " AND h.ts >= :f AND h.ts < :t " + group;
        }
        // rollups: sample-weighted mean keeps averages exact when merging buckets
        return "SELECT date_bin(CAST(:step AS interval), h.bucket_start, TIMESTAMPTZ '2000-01-01') AS bucket, "
                + "sum(h.avg_value * h.sample_count) / nullif(sum(h.sample_count), 0) AS avg_v, min(h.min_value) AS min_v, max(h.max_value) AS max_v "
                + "FROM metric m JOIN metric_rollup h ON h.metric_id = m.id AND h.resolution = '" + ("5m".equals(table) ? "5m" : "1h") + "' "
                + "WHERE " + filter + " AND h.bucket_start >= :f AND h.bucket_start < :t " + group;
    }

    /** Nullable numeric column → Double (PostgreSQL numeric is returned as BigDecimal). */
    static Double dbl(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Object v = rs.getObject(col);
        return v == null ? null : ((Number) v).doubleValue();
    }
}
