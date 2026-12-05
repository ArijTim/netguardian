package com.netguardian.monitoring.polling;

import com.netguardian.monitoring.polling.CounterRate.Sample;
import com.netguardian.monitoring.polling.PollingPorts.AlertSignal;
import com.netguardian.monitoring.polling.PollingPorts.IcmpRequest;
import com.netguardian.monitoring.polling.PollingPorts.IcmpResult;
import com.netguardian.monitoring.polling.PollingPorts.IcmpTarget;
import com.netguardian.monitoring.polling.PollingPorts.Inventory;
import com.netguardian.monitoring.polling.PollingPorts.InventoryInterface;
import com.netguardian.monitoring.polling.PollingPorts.KnownInterface;
import com.netguardian.monitoring.polling.PollingPorts.MonitorableDevice;
import com.netguardian.monitoring.polling.PollingPorts.SnmpInterface;
import com.netguardian.monitoring.polling.PollingPorts.SnmpRequest;
import com.netguardian.monitoring.polling.PollingPorts.SnmpResponse;
import com.netguardian.monitoring.polling.StatusEvaluator.State;
import com.netguardian.monitoring.polling.StatusEvaluator.Thresholds;
import com.netguardian.monitoring.service.EventStream;
import com.netguardian.monitoring.service.MetricStore;
import com.netguardian.monitoring.service.MonitoringService;
import com.netguardian.monitoring.web.Dtos.MonitoringConfig;
import jakarta.annotation.PreDestroy;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polling orchestration: every tick, picks devices whose ICMP / SNMP checks are due, calls the Python collector,
 * persists checks and metrics, runs the status state machine and the threshold rules. Calls to other services
 * (status push, alerts) are executed after the database transaction commits, never inside it.
 */
@Component
public class PollingEngine {

    private static final Logger log = LoggerFactory.getLogger(PollingEngine.class);
    private static final List<String> COUNTER_KEYS = List.of("inOctets", "outOctets", "inErrors", "outErrors", "inDiscards", "outDiscards");

    private final PollingPorts ports;
    private final MonitoringService monitoring;
    private final MetricStore metrics;
    private final RuleEvaluator rules;
    private final EventStream stream;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean enabled;
    private final int batchSize;
    private final Duration deviceRefresh;
    private final ExecutorService snmpPool;

    private volatile List<MonitorableDevice> devices = List.of();
    private volatile Instant devicesAt = Instant.EPOCH;
    private final Set<UUID> snmpInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Instant> lastStatusPush = new ConcurrentHashMap<>();

    public PollingEngine(PollingPorts ports, MonitoringService monitoring, MetricStore metrics, RuleEvaluator rules, EventStream stream,
                         JdbcTemplate jdbc, TransactionTemplate tx, Clock clock,
                         @Value("${netguardian.polling.enabled:true}") boolean enabled,
                         @Value("${netguardian.polling.icmp-batch-size:50}") int batchSize,
                         @Value("${netguardian.polling.device-refresh-seconds:60}") int deviceRefreshSeconds,
                         @Value("${netguardian.polling.snmp-threads:4}") int snmpThreads) {
        this.ports = ports;
        this.monitoring = monitoring;
        this.metrics = metrics;
        this.rules = rules;
        this.stream = stream;
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
        this.deviceRefresh = Duration.ofSeconds(deviceRefreshSeconds);
        this.snmpPool = Executors.newFixedThreadPool(Math.max(1, snmpThreads), r -> {
            Thread t = new Thread(r, "snmp-poller");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        snmpPool.shutdownNow();
    }

    // ------------------------------------------------------------------ scheduling
    @Scheduled(fixedDelayString = "${netguardian.polling.tick-ms:5000}", initialDelay = 10_000)
    public void scheduledTick() {
        if (enabled) tick();
    }

    /** One polling round (public for tests and on-demand use). */
    public void tick() {
        Instant now = clock.instant();
        List<MonitorableDevice> list;
        try {
            list = devices(now);
        } catch (RuntimeException e) {
            log.warn("device-service unavailable, polling skipped: {}", e.getMessage());
            return;
        }
        Map<UUID, MonitoringConfig> configs = new HashMap<>();
        list.forEach(d -> configs.put(d.id(), monitoring.config(d.id())));
        Map<UUID, Instant[]> due = dueTimes(list);

        List<MonitorableDevice> icmpDue = list.stream().filter(d -> configs.get(d.id()).icmpEnabled())
                .filter(d -> isDue(due.get(d.id()), 0, now)).toList();
        pollIcmp(icmpDue, configs);

        for (MonitorableDevice d : list) {
            if (d.credentialId() != null && snmpEnabled(d, configs.get(d.id())) && isDue(due.get(d.id()), 1, now) && snmpInFlight.add(d.id())) {
                snmpPool.submit(() -> {
                    try {
                        pollSnmp(d, configs.get(d.id()));
                    } catch (RuntimeException e) {
                        log.warn("SNMP poll of {} failed: {}", d.name(), e.getMessage());
                    } finally {
                        snmpInFlight.remove(d.id());
                    }
                });
            }
        }
    }

    /** Immediate ICMP (+ SNMP) poll of one device, used by POST /monitoring/devices/{id}/poll-now. */
    public boolean pollNow(UUID deviceId) {
        MonitorableDevice d = devices(clock.instant()).stream().filter(x -> x.id().equals(deviceId)).findFirst().orElse(null);
        if (d == null) { // created since the last refresh?
            refreshDevices();
            d = devices(clock.instant()).stream().filter(x -> x.id().equals(deviceId)).findFirst().orElse(null);
        }
        if (d == null) return false;
        MonitorableDevice dev = d;
        MonitoringConfig cfg = monitoring.config(deviceId);
        pollIcmp(List.of(dev), Map.of(deviceId, cfg));
        if (dev.credentialId() != null && snmpEnabled(dev, cfg) && snmpInFlight.add(dev.id())) {
            snmpPool.submit(() -> {
                try { pollSnmp(dev, cfg); } finally { snmpInFlight.remove(dev.id()); }
            });
        }
        return true;
    }

    /** Forces the device list to be re-read from device-service on the next use. */
    public void refreshDevices() {
        devicesAt = Instant.EPOCH;
    }

    private List<MonitorableDevice> devices(Instant now) {
        if (Duration.between(devicesAt, now).compareTo(deviceRefresh) >= 0) {
            List<MonitorableDevice> fresh = ports.monitorableDevices();
            devices = fresh == null ? List.of() : fresh;
            devicesAt = now;
        }
        return devices;
    }

    /** Explicit config wins; without one, SNMP is on as soon as the device has a credential. */
    static boolean snmpEnabled(MonitorableDevice d, MonitoringConfig cfg) {
        return cfg.version() > 0 ? cfg.snmpEnabled() : d.credentialId() != null;
    }

    private Map<UUID, Instant[]> dueTimes(List<MonitorableDevice> list) {
        Map<UUID, Instant[]> out = new HashMap<>();
        if (list.isEmpty()) return out;
        jdbc.query("SELECT device_id, next_icmp_due_at, next_snmp_due_at FROM device_monitoring_state", rs -> {
            Timestamp i = rs.getTimestamp(2);
            Timestamp s = rs.getTimestamp(3);
            out.put(rs.getObject(1, UUID.class), new Instant[] {i == null ? null : i.toInstant(), s == null ? null : s.toInstant()});
        });
        return out;
    }

    private static boolean isDue(Instant[] due, int idx, Instant now) {
        return due == null || due[idx] == null || !due[idx].isAfter(now);
    }

    // ------------------------------------------------------------------ ICMP
    private void pollIcmp(List<MonitorableDevice> list, Map<UUID, MonitoringConfig> configs) {
        if (list.isEmpty()) return;
        Map<UUID, MonitorableDevice> byId = list.stream().collect(Collectors.toMap(MonitorableDevice::id, d -> d));
        // one collector request per (packet count, timeout) group and batch
        Map<String, List<MonitorableDevice>> groups = list.stream().collect(Collectors.groupingBy(d -> {
            MonitoringConfig c = configs.get(d.id());
            return c.icmpPacketCount() + ":" + c.icmpTimeoutMs();
        }, LinkedHashMap::new, Collectors.toList()));
        for (List<MonitorableDevice> group : groups.values()) {
            MonitoringConfig c = configs.get(group.get(0).id());
            for (int i = 0; i < group.size(); i += batchSize) {
                List<MonitorableDevice> batch = group.subList(i, Math.min(group.size(), i + batchSize));
                List<IcmpResult> results;
                try {
                    var res = ports.icmp(new IcmpRequest(batch.stream().map(d -> new IcmpTarget(d.id(), d.ipAddress())).toList(),
                            c.icmpPacketCount(), c.icmpTimeoutMs(), 200));
                    results = res == null || res.results() == null ? List.of() : res.results();
                } catch (RuntimeException e) {
                    // The collector being down is NOT evidence that devices are down: record nothing, retry next tick.
                    log.warn("collector unavailable for ICMP batch of {}: {}", batch.size(), e.getMessage());
                    continue;
                }
                for (IcmpResult r : results) {
                    MonitorableDevice d = byId.get(r.deviceId());
                    if (d != null) handleIcmp(d, configs.get(d.id()), r);
                }
            }
        }
    }

    void handleIcmp(MonitorableDevice d, MonitoringConfig cfg, IcmpResult r) {
        List<Runnable> after = new ArrayList<>();
        tx.executeWithoutResult(st -> {
            Instant at = r.startedAt() == null ? clock.instant() : r.startedAt();
            String source = r.source() == null ? "REAL" : r.source();
            jdbc.update("""
                    INSERT INTO monitoring_check (device_id, check_type, started_at, duration_ms, success, packets_sent, packets_received,
                      packet_loss_pct, rtt_min_ms, rtt_avg_ms, rtt_max_ms, error_code, error_message, source)
                    VALUES (?, 'ICMP', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    d.id(), Timestamp.from(at), r.durationMs(), r.reachable(), r.packetsSent(), r.packetsReceived(), r.packetLossPct(),
                    r.rttMinMs(), r.rttAvgMs(), r.rttMaxMs(), r.reachable() ? null : "TIMEOUT", trim(r.error(), 500), source);

            metrics.record(d.id(), null, "icmp.reachable", source, at, r.reachable() ? 1 : 0);
            metrics.record(d.id(), null, "icmp.loss_pct", source, at, r.packetLossPct());
            if (r.reachable() && r.rttAvgMs() != null) metrics.record(d.id(), null, "icmp.rtt_avg_ms", source, at, r.rttAvgMs());
            if (r.reachable() && r.rttMaxMs() != null) metrics.record(d.id(), null, "icmp.rtt_max_ms", source, at, r.rttMaxMs());

            State prev = loadState(d.id());
            var outcome = StatusEvaluator.evaluate(prev, r.reachable(), r.rttAvgMs(), r.packetLossPct(),
                    new Thresholds(cfg.failureThreshold(), cfg.recoveryThreshold(), cfg.latencyWarningMs(), cfg.lossWarningPct()));
            State next = outcome.next();
            Instant nextDue = at.plusSeconds(cfg.icmpIntervalS());
            jdbc.update("""
                    INSERT INTO device_monitoring_state (device_id, status, consecutive_failures, consecutive_successes, last_check_at,
                      last_success_at, last_status_change_at, last_rtt_ms, last_loss_pct, next_icmp_due_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                    ON CONFLICT (device_id) DO UPDATE SET status = EXCLUDED.status, consecutive_failures = EXCLUDED.consecutive_failures,
                      consecutive_successes = EXCLUDED.consecutive_successes, last_check_at = EXCLUDED.last_check_at,
                      last_success_at = COALESCE(EXCLUDED.last_success_at, device_monitoring_state.last_success_at),
                      last_status_change_at = COALESCE(EXCLUDED.last_status_change_at, device_monitoring_state.last_status_change_at),
                      last_rtt_ms = EXCLUDED.last_rtt_ms, last_loss_pct = EXCLUDED.last_loss_pct,
                      next_icmp_due_at = EXCLUDED.next_icmp_due_at, updated_at = now()""",
                    d.id(), next.status(), next.consecutiveFailures(), next.consecutiveSuccesses(), Timestamp.from(at),
                    r.reachable() ? Timestamp.from(at) : null, outcome.changed() ? Timestamp.from(at) : null,
                    r.reachable() ? r.rttAvgMs() : null, r.packetLossPct(), Timestamp.from(nextDue));

            if (outcome.changed()) {
                jdbc.update("INSERT INTO device_status_transition (device_id, from_status, to_status, reason, occurred_at) VALUES (?, ?, ?, ?, ?)",
                        d.id(), prev.status(), next.status(), outcome.reason(), Timestamp.from(at));
                after.add(() -> ports.pushStatus(d.id(), next.status(), r.reachable() ? at : null, at));
                after.addAll(statusAlerts(d, prev.status(), next.status(), outcome.reason(), source));
                lastStatusPush.put(d.id(), at);
                after.add(() -> stream.publish(Map.of("type", "device.status", "deviceId", d.id(), "deviceName", d.name(),
                        "from", prev.status(), "to", next.status(), "at", at.toString())));
            } else if (r.reachable() && Duration.between(lastStatusPush.getOrDefault(d.id(), Instant.EPOCH), at).getSeconds() >= 60) {
                lastStatusPush.put(d.id(), at); // refresh "last successful check" in the inventory at most once a minute
                after.add(() -> ports.pushStatus(d.id(), next.status(), at, null));
            }
            if (r.reachable() && r.rttAvgMs() != null) after.addAll(ruleActions(d, null, null, "icmp.rtt_avg_ms", r.rttAvgMs(), source));
            after.addAll(ruleActions(d, null, null, "icmp.loss_pct", r.packetLossPct(), source));
            Map<String, Object> ev = new HashMap<>();
            ev.put("type", "check.completed");
            ev.put("deviceId", d.id());
            ev.put("success", r.reachable());
            ev.put("at", at.toString());
            if (r.rttAvgMs() != null) ev.put("rttMs", r.rttAvgMs());
            after.add(() -> stream.publish(ev));
        });
        runAll(after);
    }

    /** DOWN → CRITICAL alert (auto-incident outside the lab); WARNING → WARNING alert; recovery clears them. */
    private List<Runnable> statusAlerts(MonitorableDevice d, String from, String to, String reason, String source) {
        String downFp = d.id() + "|status|DOWN";
        String warnFp = d.id() + "|status|DEGRADED";
        List<Runnable> out = new ArrayList<>();
        switch (to) {
            case "DOWN" -> {
                out.add(() -> ports.raiseAlert(new AlertSignal(downFp, "STATUS", "CRITICAL", "Device DOWN — " + d.name(), reason, d.id(), d.name(),
                        null, "icmp.reachable", 0.0, 1.0, null, null, !"LAB".equals(d.environment()), source)));
                if ("WARNING".equals(from)) out.add(() -> ports.clearAlert(warnFp));
            }
            case "WARNING" -> {
                out.add(() -> ports.raiseAlert(new AlertSignal(warnFp, "STATUS", "WARNING", "Device degraded — " + d.name(), reason, d.id(), d.name(),
                        null, null, null, null, null, null, false, source)));
                if ("DOWN".equals(from)) out.add(() -> ports.clearAlert(downFp));
            }
            case "UP" -> {
                if ("DOWN".equals(from)) out.add(() -> ports.clearAlert(downFp));
                if ("WARNING".equals(from)) out.add(() -> ports.clearAlert(warnFp));
            }
            default -> { }
        }
        return out;
    }

    private State loadState(UUID deviceId) {
        List<State> rows = jdbc.query("SELECT status, consecutive_failures, consecutive_successes FROM device_monitoring_state WHERE device_id = ? FOR UPDATE",
                (rs, n) -> new State(rs.getString(1), rs.getInt(2), rs.getInt(3)), deviceId);
        return rows.isEmpty() ? State.initial() : rows.get(0);
    }

    // ------------------------------------------------------------------ SNMP
    void pollSnmp(MonitorableDevice d, MonitoringConfig cfg) {
        Instant started = clock.instant();
        SnmpResponse res;
        try {
            var cred = ports.credential(d.credentialId());
            res = ports.snmp(new SnmpRequest(d.id(), d.ipAddress(), cfg.snmpTimeoutMs(), cfg.snmpRetries(), List.of("system", "interfaces", "host"), cred));
        } catch (RuntimeException e) {
            log.warn("collector or device-service unavailable for SNMP poll of {}: {}", d.name(), e.getMessage());
            scheduleSnmp(d.id(), started.plusSeconds(Math.min(cfg.snmpIntervalS(), 60))); // retry sooner, record nothing
            return;
        }
        SnmpResponse r = res;
        List<KnownInterface> known = List.of();
        if (r.success()) {
            try {
                known = pushInventory(d, r);
            } catch (RuntimeException e) {
                log.warn("device-service rejected SNMP inventory of {}: {}", d.name(), e.getMessage());
            }
        }
        Map<Integer, KnownInterface> byIndex = known.stream().collect(Collectors.toMap(KnownInterface::ifIndex, k -> k, (a, b) -> a));
        List<Runnable> after = new ArrayList<>();
        tx.executeWithoutResult(st -> {
            Instant at = r.collectedAt() == null ? started : r.collectedAt();
            String source = r.source() == null ? "REAL" : r.source();
            jdbc.update("""
                    INSERT INTO monitoring_check (device_id, check_type, started_at, duration_ms, success, error_code, error_message, source)
                    VALUES (?, 'SNMP', ?, ?, ?, ?, ?, ?)""", d.id(), Timestamp.from(at), r.durationMs(), r.success(), r.errorCode(), trim(r.error(), 500), source);
            jdbc.update("""
                    INSERT INTO device_monitoring_state (device_id, next_snmp_due_at) VALUES (?, ?)
                    ON CONFLICT (device_id) DO UPDATE SET next_snmp_due_at = EXCLUDED.next_snmp_due_at, updated_at = now()""",
                    d.id(), Timestamp.from(at.plusSeconds(cfg.snmpIntervalS())));
            if (!r.success()) return;
            long uptime = r.system() == null || r.system().sysUpTimeTicks() == null ? -1 : r.system().sysUpTimeTicks();
            if (uptime >= 0) metrics.record(d.id(), null, "sys.uptime_s", source, at, uptime / 100.0);
            if (r.host() != null && r.host().cpuUtilPct() != null) {
                metrics.record(d.id(), null, "cpu.util_pct", source, at, r.host().cpuUtilPct());
                after.addAll(ruleActions(d, null, null, "cpu.util_pct", r.host().cpuUtilPct(), source));
            }
            if (r.host() != null && r.host().memUtilPct() != null) {
                metrics.record(d.id(), null, "mem.util_pct", source, at, r.host().memUtilPct());
                after.addAll(ruleActions(d, null, null, "mem.util_pct", r.host().memUtilPct(), source));
            }
            for (SnmpInterface i : r.interfaces() == null ? List.<SnmpInterface>of() : r.interfaces()) {
                KnownInterface k = byIndex.get(i.ifIndex());
                if (k == null || !k.monitored()) continue;
                recordInterfaceStatus(d.id(), k.id(), i, at);
                if (uptime >= 0) after.addAll(interfaceRates(d, k, i, uptime, at, source));
            }
        });
        runAll(after);
    }

    private List<KnownInterface> pushInventory(MonitorableDevice d, SnmpResponse r) {
        var sys = r.system();
        List<InventoryInterface> ifs = (r.interfaces() == null ? List.<SnmpInterface>of() : r.interfaces()).stream()
                .map(i -> new InventoryInterface(i.ifIndex(), trim(i.name(), 128), trim(i.descr(), 255), trim(i.alias(), 255), i.type(), i.speedBps(),
                        i.mac(), i.mtu(), i.adminStatus(), i.operStatus())).toList();
        List<KnownInterface> known = ports.pushInventory(d.id(), new Inventory(sys == null ? null : sys.sysName(), sys == null ? null : sys.sysDescr(),
                sys == null ? null : sys.sysObjectId(), sys == null || sys.sysUpTimeTicks() == null ? null : sys.sysUpTimeTicks() / 100, ifs));
        return known == null ? List.of() : known;
    }

    private void recordInterfaceStatus(UUID deviceId, UUID ifId, SnmpInterface i, Instant at) {
        List<String> last = jdbc.query("SELECT admin_status || '/' || oper_status FROM interface_status_event WHERE interface_id = ? ORDER BY occurred_at DESC LIMIT 1",
                (rs, n) -> rs.getString(1), ifId);
        String now = i.adminStatus() + "/" + i.operStatus();
        if (last.isEmpty() || !last.get(0).equals(now)) {
            jdbc.update("INSERT INTO interface_status_event (device_id, interface_id, admin_status, oper_status, occurred_at) VALUES (?, ?, ?, ?, ?)",
                    deviceId, ifId, i.adminStatus(), i.operStatus(), Timestamp.from(at));
        }
    }

    /** Counter → rate per interface, with the previous raw value kept in snmp_counter_state. */
    private List<Runnable> interfaceRates(MonitorableDevice d, KnownInterface k, SnmpInterface i, long uptime, Instant at, String source) {
        List<Runnable> actions = new ArrayList<>();
        Long speed = i.speedBps() != null && i.speedBps() > 0 ? i.speedBps() : k.speedBps();
        Map<String, Sample> previous = new HashMap<>();
        jdbc.query("SELECT counter_key, counter_bits, raw_value, sys_uptime_ticks, discontinuity_time, sampled_at FROM snmp_counter_state WHERE interface_id = ?",
                rs -> {
                    previous.put(rs.getString(1), new Sample(rs.getBigDecimal(3).toBigIntegerExact(), rs.getInt(2), rs.getLong(4),
                            (Long) rs.getObject(5), rs.getTimestamp(6).toInstant()));
                }, k.id());
        for (String key : COUNTER_KEYS) {
            var c = i.counters() == null ? null : i.counters().get(key);
            if (c == null || c.value() == null) continue;
            Sample cur = new Sample(new BigInteger(c.value()), c.bits(), uptime, i.counterDiscontinuityTime(), at);
            OptionalDouble rate = CounterRate.perSecond(previous.get(key), cur);
            jdbc.update("""
                    INSERT INTO snmp_counter_state (interface_id, counter_key, counter_bits, raw_value, sys_uptime_ticks, discontinuity_time, sampled_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (interface_id, counter_key) DO UPDATE SET counter_bits = EXCLUDED.counter_bits, raw_value = EXCLUDED.raw_value,
                      sys_uptime_ticks = EXCLUDED.sys_uptime_ticks, discontinuity_time = EXCLUDED.discontinuity_time, sampled_at = EXCLUDED.sampled_at""",
                    k.id(), key, c.bits(), new java.math.BigDecimal(cur.raw()), uptime, i.counterDiscontinuityTime(), Timestamp.from(at));
            if (rate.isEmpty()) continue;
            double v = rate.getAsDouble();
            Consumer<String> rec = metricKey -> {
                double value = metricKey.endsWith("_bps") ? v * 8 : v;
                metrics.record(d.id(), k.id(), metricKey, source, at, value);
                actions.addAll(ruleActions(d, k.id(), k.name(), metricKey, value, source));
            };
            switch (key) {
                case "inOctets" -> {
                    rec.accept("if.in_bps");
                    CounterRate.utilizationPct(v * 8, speed).ifPresent(u -> {
                        metrics.record(d.id(), k.id(), "if.util_in_pct", source, at, u);
                        actions.addAll(ruleActions(d, k.id(), k.name(), "if.util_in_pct", u, source));
                    });
                }
                case "outOctets" -> {
                    rec.accept("if.out_bps");
                    CounterRate.utilizationPct(v * 8, speed).ifPresent(u -> {
                        metrics.record(d.id(), k.id(), "if.util_out_pct", source, at, u);
                        actions.addAll(ruleActions(d, k.id(), k.name(), "if.util_out_pct", u, source));
                    });
                }
                case "inErrors" -> rec.accept("if.in_errors");
                case "outErrors" -> rec.accept("if.out_errors");
                case "inDiscards" -> rec.accept("if.in_discards");
                case "outDiscards" -> rec.accept("if.out_discards");
                default -> { }
            }
        }
        return actions;
    }

    private void scheduleSnmp(UUID deviceId, Instant next) {
        jdbc.update("""
                INSERT INTO device_monitoring_state (device_id, next_snmp_due_at) VALUES (?, ?)
                ON CONFLICT (device_id) DO UPDATE SET next_snmp_due_at = EXCLUDED.next_snmp_due_at, updated_at = now()""",
                deviceId, Timestamp.from(next));
    }

    // ------------------------------------------------------------------ rules & side effects
    private List<Runnable> ruleActions(MonitorableDevice d, UUID ifId, String ifName, String key, double value, String source) {
        List<Runnable> out = new ArrayList<>();
        for (RuleEvaluator.Action a : rules.evaluate(d.id(), d.name(), d.type(), d.environment(), ifId, ifName, key, value, source)) {
            if (a instanceof RuleEvaluator.Fire f) out.add(() -> ports.raiseAlert(f.signal()));
            else if (a instanceof RuleEvaluator.Clear c) out.add(() -> ports.clearAlert(c.fingerprint()));
        }
        return out;
    }

    private void runAll(List<Runnable> actions) {
        for (Runnable r : actions) {
            try {
                r.run();
            } catch (RuntimeException e) {
                log.warn("post-commit action failed: {}", e.getMessage()); // e.g. incident-service briefly down
            }
        }
    }

    private static String trim(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
