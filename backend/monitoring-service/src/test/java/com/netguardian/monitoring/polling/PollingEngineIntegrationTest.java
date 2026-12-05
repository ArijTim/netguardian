package com.netguardian.monitoring.polling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.netguardian.monitoring.config.MonitoringConfiguration.Siblings;
import com.netguardian.monitoring.polling.PollingPorts.AlertSignal;
import com.netguardian.monitoring.polling.PollingPorts.Counter;
import com.netguardian.monitoring.polling.PollingPorts.IcmpResponse;
import com.netguardian.monitoring.polling.PollingPorts.IcmpResult;
import com.netguardian.monitoring.polling.PollingPorts.KnownInterface;
import com.netguardian.monitoring.polling.PollingPorts.MonitorableDevice;
import com.netguardian.monitoring.polling.PollingPorts.SnmpHost;
import com.netguardian.monitoring.polling.PollingPorts.SnmpInterface;
import com.netguardian.monitoring.polling.PollingPorts.SnmpResponse;
import com.netguardian.monitoring.polling.PollingPorts.SnmpSystem;
import com.netguardian.monitoring.service.MonitoringService;
import com.netguardian.monitoring.web.Dtos.RuleRequest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Polling pipeline on PostgreSQL 16; the collector, device-service and incident-service are mocked. */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PollingEngineIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=monitoring");
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> "integration-test-secret-0123456789abcdef");
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("netguardian.polling.enabled", () -> "false"); // ticks are driven by the test
        r.add("netguardian.anomaly.enabled", () -> "false");
        r.add("eureka.client.enabled", () -> "false");
    }

    @Autowired PollingEngine engine;
    @Autowired MonitoringService monitoring;
    @Autowired MaintenanceJob maintenance;
    @Autowired RuleEvaluator rules;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PollingPorts ports;
    @MockitoBean Siblings siblings;

    static MonitorableDevice dev(String name, String env, UUID cred) {
        return new MonitorableDevice(UUID.randomUUID(), name, "192.168.77." + (Math.abs(name.hashCode()) % 200 + 1), "ROUTER", env, cred);
    }

    static IcmpResult icmp(MonitorableDevice d, boolean ok, Double rtt) {
        return new IcmpResult(d.id(), d.ipAddress(), ok, 4, ok ? 4 : 0, ok ? 0 : 100, rtt, rtt, rtt, Instant.now(), 100, ok ? null : "timeout", "REAL");
    }

    String status(UUID id) {
        return jdbc.queryForObject("SELECT status FROM device_monitoring_state WHERE device_id = ?", String.class, id);
    }

    @Test
    void tickBatchesDueDevicesAndRecordsChecksMetricsAndStatus() {
        var a = dev("rt-a", "PRODUCTION", null);
        var b = dev("rt-b", "LAB", null);
        when(ports.monitorableDevices()).thenReturn(List.of(a, b));
        when(ports.icmp(any())).thenReturn(new IcmpResponse(List.of(icmp(a, true, 2.0), icmp(b, false, null))));
        engine.refreshDevices();

        engine.tick();

        var captor = ArgumentCaptor.forClass(PollingPorts.IcmpRequest.class);
        verify(ports).icmp(captor.capture());
        assertThat(captor.getValue().targets()).hasSize(2);
        assertThat(status(a.id())).isEqualTo("UP");
        assertThat(status(b.id())).isEqualTo("UNKNOWN"); // one failure is not enough
        verify(ports).pushStatus(eq(a.id()), eq("UP"), any(), any());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM monitoring_check WHERE device_id = ? AND check_type = 'ICMP'", Long.class, a.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT last_value FROM metric WHERE device_id = ? AND metric_key = 'icmp.rtt_avg_ms'", Double.class, a.id())).isEqualTo(2.0);

        // not due again: a second tick right away does not call the collector
        clearInvocations(ports);
        engine.tick();
        verify(ports, never()).icmp(any());
    }

    @Test
    void collectorOutageIsNotTreatedAsDeviceOutage() {
        var a = dev("rt-outage", "PRODUCTION", null);
        when(ports.monitorableDevices()).thenReturn(List.of(a));
        when(ports.icmp(any())).thenThrow(new RuntimeException("connection refused"));
        engine.pollNow(a.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM monitoring_check WHERE device_id = ?", Long.class, a.id())).isZero();
        verify(ports, never()).raiseAlert(any());
    }

    @Test
    void downAfterThresholdRaisesAlertAndRecoveryClearsIt() {
        var p = dev("ap-prod", "PRODUCTION", null);
        var lab = dev("lab-host", "LAB", null);
        var cfg = monitoring.config(p.id());
        for (int i = 0; i < 3; i++) {
            engine.handleIcmp(p, cfg, icmp(p, false, null));
            engine.handleIcmp(lab, cfg, icmp(lab, false, null));
        }
        assertThat(status(p.id())).isEqualTo("DOWN");
        var alert = ArgumentCaptor.forClass(AlertSignal.class);
        verify(ports, atLeastOnce()).raiseAlert(alert.capture());
        AlertSignal prodAlert = alert.getAllValues().stream().filter(s -> s.deviceId().equals(p.id())).findFirst().orElseThrow();
        assertThat(prodAlert.fingerprint()).isEqualTo(p.id() + "|status|DOWN");
        assertThat(prodAlert.severity()).isEqualTo("CRITICAL");
        assertThat(prodAlert.autoIncident()).isTrue();
        assertThat(alert.getAllValues().stream().filter(s -> s.deviceId().equals(lab.id())).findFirst().orElseThrow().autoIncident()).isFalse();
        assertThat(jdbc.queryForObject("SELECT reason FROM device_status_transition WHERE device_id = ? AND to_status = 'DOWN'", String.class, p.id()))
                .isEqualTo("3 consecutive ICMP checks failed");

        engine.handleIcmp(p, cfg, icmp(p, true, 1.0));
        assertThat(status(p.id())).isEqualTo("DOWN"); // recovery threshold = 2
        verify(ports, never()).clearAlert(p.id() + "|status|DOWN");
        engine.handleIcmp(p, cfg, icmp(p, true, 1.0));
        assertThat(status(p.id())).isEqualTo("UP");
        verify(ports).clearAlert(p.id() + "|status|DOWN");
    }

    static SnmpResponse snmp(MonitorableDevice d, long uptimeTicks, long inOctets, String oper, double cpu) {
        var iface = new SnmpInterface(2, "eth0", "eth0", "uplink", 6, 1500, 1_000_000_000L, "02:42:ac:11:00:02", "UP", oper,
                Map.of("inOctets", new Counter(Long.toString(inOctets), 64), "outOctets", new Counter("1000", 64), "inErrors", new Counter("5", 32)), 0L);
        return new SnmpResponse(d.id(), Instant.now(), 120, true, "REAL", new SnmpSystem("Linux lab", "1.3.6.1.4.1.8072.3.2.10", "lab-router-1", uptimeTicks, "lab"),
                List.of(iface), new SnmpHost(cpu, 30.0), List.of(), null, null);
    }

    @Test
    void snmpCountersBecomeRatesAndRulesFireAndClear() {
        var d = dev("lab-router-snmp", "PRODUCTION", UUID.randomUUID());
        UUID ifId = UUID.randomUUID();
        when(ports.credential(any())).thenReturn(new PollingPorts.Credential("V2C", 161, "c", null, null, null, null, null, null));
        when(ports.pushInventory(eq(d.id()), any())).thenReturn(List.of(new KnownInterface(ifId, 2, "eth0", 1_000_000_000L, true)));
        monitoring.saveRule(null, new RuleRequest("CPU high", "cpu.util_pct", "GT", 50.0, 0, "HIGH", null, null, true, true));
        rules.invalidate();
        var cfg = monitoring.config(d.id());

        when(ports.snmp(any())).thenReturn(snmp(d, 100_000, 1_000_000_000L, "UP", 80));
        engine.pollSnmp(d, cfg);
        // first sample: no rate yet, but CPU, uptime and the interface status event are stored; the rule fires
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric WHERE interface_id = ? AND metric_key = 'if.in_bps'", Long.class, ifId)).isZero();
        assertThat(jdbc.queryForObject("SELECT last_value FROM metric WHERE device_id = ? AND metric_key = 'cpu.util_pct'", Double.class, d.id())).isEqualTo(80.0);
        var fired = ArgumentCaptor.forClass(AlertSignal.class);
        verify(ports).raiseAlert(fired.capture());
        assertThat(fired.getValue().source()).isEqualTo("RULE");
        assertThat(fired.getValue().autoIncident()).isTrue();

        // +30 s of agent uptime, +37,500,000 octets → 10 Mbit/s = 1 % of 1 Gbit/s
        when(ports.snmp(any())).thenReturn(snmp(d, 103_000, 1_037_500_000L, "DOWN", 10));
        engine.pollSnmp(d, cfg);
        assertThat(jdbc.queryForObject("SELECT last_value FROM metric WHERE interface_id = ? AND metric_key = 'if.in_bps'", Double.class, ifId)).isEqualTo(10_000_000.0);
        assertThat(jdbc.queryForObject("SELECT last_value FROM metric WHERE interface_id = ? AND metric_key = 'if.util_in_pct'", Double.class, ifId)).isEqualTo(1.0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM interface_status_event WHERE interface_id = ?", Long.class, ifId)).isEqualTo(2); // UP then DOWN
        verify(ports).clearAlert(fired.getValue().fingerprint());

        // agent reboot (uptime went back): the sample is discarded, not turned into a huge rate
        when(ports.snmp(any())).thenReturn(snmp(d, 500, 2_000L, "UP", 10));
        engine.pollSnmp(d, cfg);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric_history h JOIN metric m ON m.id = h.metric_id WHERE m.interface_id = ? AND m.metric_key = 'if.in_bps'",
                Long.class, ifId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM monitoring_check WHERE device_id = ? AND check_type = 'SNMP' AND success", Long.class, d.id())).isEqualTo(3);
    }

    @Test
    void failedSnmpIsRecordedWithItsErrorCode() {
        var d = dev("snmp-auth-fail", "PRODUCTION", UUID.randomUUID());
        when(ports.credential(any())).thenReturn(new PollingPorts.Credential("V2C", 161, "c", null, null, null, null, null, null));
        when(ports.snmp(any())).thenReturn(new SnmpResponse(d.id(), Instant.now(), 2000, false, "REAL", null, List.of(), null, List.of(), "No SNMP response", "TIMEOUT"));
        engine.pollSnmp(d, monitoring.config(d.id()));
        assertThat(jdbc.queryForObject("SELECT error_code FROM monitoring_check WHERE device_id = ? AND check_type = 'SNMP'", String.class, d.id())).isEqualTo("TIMEOUT");
        verify(ports, never()).pushInventory(eq(d.id()), any());
    }

    @Test
    void maintenanceBuildsRollups() {
        UUID dev = UUID.randomUUID();
        Long mid = jdbc.queryForObject("INSERT INTO metric (device_id, metric_key, unit, source) VALUES (?, 'icmp.rtt_avg_ms', 'ms', 'REAL') RETURNING id", Long.class, dev);
        Instant base = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS);
        for (int i = 0; i < 10; i++) {
            jdbc.update("INSERT INTO metric_history (metric_id, ts, value) VALUES (?, ?, ?)", mid, Timestamp.from(base.plusSeconds(i * 60L)), i < 5 ? 2.0 : 4.0);
        }
        maintenance.run();
        Map<String, Object> five = jdbc.queryForMap("SELECT avg_value, sample_count FROM metric_rollup WHERE metric_id = ? AND resolution = '5m' AND bucket_start = ?",
                mid, Timestamp.from(base));
        assertThat(((Number) five.get("avg_value")).doubleValue()).isEqualTo(2.0);
        assertThat(((Number) five.get("sample_count")).intValue()).isEqualTo(5);
        Map<String, Object> hour = jdbc.queryForMap("SELECT avg_value, sample_count FROM metric_rollup WHERE metric_id = ? AND resolution = '1h' AND bucket_start = ?",
                mid, Timestamp.from(base));
        assertThat(((Number) hour.get("avg_value")).doubleValue()).isEqualTo(3.0);
        assertThat(((Number) hour.get("sample_count")).intValue()).isEqualTo(10);
        maintenance.run(); // idempotent
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric_rollup WHERE metric_id = ?", Long.class, mid)).isEqualTo(3);
    }
}
