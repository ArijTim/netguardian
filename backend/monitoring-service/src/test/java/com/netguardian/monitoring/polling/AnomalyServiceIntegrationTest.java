package com.netguardian.monitoring.polling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.netguardian.monitoring.config.MonitoringConfiguration.Siblings;
import com.netguardian.monitoring.polling.PollingPorts.AlertSignal;
import com.netguardian.monitoring.polling.PollingPorts.AnalysisRequest;
import com.netguardian.monitoring.polling.PollingPorts.AnalysisResponse;
import com.netguardian.monitoring.polling.PollingPorts.AnomalyOut;
import com.netguardian.monitoring.polling.PollingPorts.MonitorableDevice;
import com.netguardian.monitoring.service.MetricStore;
import java.time.Duration;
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

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class AnomalyServiceIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=monitoring");
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> "integration-test-secret-0123456789abcdef");
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("netguardian.polling.enabled", () -> "false");
        r.add("netguardian.anomaly.enabled", () -> "false");
        r.add("eureka.client.enabled", () -> "false");
    }

    @Autowired AnomalyService service;
    @Autowired MetricStore store;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PollingPorts ports;
    @MockitoBean Siblings siblings;

    static AnomalyOut found(UUID dev, String severity, double observed) {
        return new AnomalyOut(dev, null, "icmp.rtt_avg_ms", "ZSCORE", observed, 3.0, 1.0, 5.0, 0.9, severity, Instant.now(), "HIGH",
                dev + "|-|icmp.rtt_avg_ms|HIGH", "icmp.rtt_avg_ms " + observed + " ms is 40σ above the baseline", "REAL");
    }

    @Test
    void anomaliesAreCreatedUpdatedWithoutDuplicatesAndCleared() {
        var d = new MonitorableDevice(UUID.randomUUID(), "srv-backup-01", "10.0.10.40", "SERVER", "PRODUCTION", null);
        when(ports.monitorableDevices()).thenReturn(List.of(d));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        for (int i = 0; i < 300; i++) store.record(d.id(), null, "icmp.rtt_avg_ms", "REAL", now.minus(Duration.ofMinutes(5L * i)), 3.0);
        for (int i = 0; i < 5; i++) store.record(d.id(), null, "cpu.util_pct", "REAL", now.minus(Duration.ofMinutes(5L * i)), 20); // too short → not sent

        // 1st analysis: new anomaly → ACTIVE row + one ANOMALY alert (never an automatic incident)
        when(ports.analyze(any())).thenReturn(new AnalysisResponse(List.of(found(d.id(), "WARNING", 48)), List.of()));
        service.analyze(null);
        var req = ArgumentCaptor.forClass(AnalysisRequest.class);
        verify(ports).analyze(req.capture());
        assertThat(req.getValue().series()).extracting(PollingPorts.SeriesIn::metricKey).containsExactly("icmp.rtt_avg_ms");
        assertThat(req.getValue().series().get(0).points().size()).isBetween(280, 290); // 24 h in 5-minute buckets
        var alert = ArgumentCaptor.forClass(AlertSignal.class);
        verify(ports).raiseAlert(alert.capture());
        assertThat(alert.getValue().source()).isEqualTo("ANOMALY");
        assertThat(alert.getValue().autoIncident()).isFalse();
        assertThat(alert.getValue().fingerprint()).isEqualTo("anomaly|" + d.id() + "|-|icmp.rtt_avg_ms|HIGH");

        // 2nd analysis, same fingerprint, higher severity → same row updated, severity escalated, alert re-sent once
        clearInvocations(ports);
        when(ports.monitorableDevices()).thenReturn(List.of(d));
        when(ports.analyze(any())).thenReturn(new AnalysisResponse(List.of(found(d.id(), "HIGH", 55)), List.of()));
        service.analyze(null);
        Map<String, Object> row = jdbc.queryForMap("SELECT count(*) AS n, max(occurrence_count) AS occ, max(severity) AS sev, max(observed_value) AS obs FROM anomaly WHERE device_id = ?", d.id());
        assertThat(((Number) row.get("n")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("occ")).intValue()).isEqualTo(2);
        assertThat(row.get("sev")).isEqualTo("HIGH");
        assertThat(((Number) row.get("obs")).doubleValue()).isEqualTo(55.0);
        verify(ports, times(1)).raiseAlert(any());

        // 3rd analysis, same severity → updated silently
        clearInvocations(ports);
        when(ports.monitorableDevices()).thenReturn(List.of(d));
        service.analyze(null);
        verify(ports, never()).raiseAlert(any());

        // 4th analysis: back to normal → CLEARED + alert resolved
        clearInvocations(ports);
        when(ports.monitorableDevices()).thenReturn(List.of(d));
        when(ports.analyze(any())).thenReturn(new AnalysisResponse(List.of(), List.of()));
        service.analyze(null);
        assertThat(jdbc.queryForObject("SELECT status FROM anomaly WHERE device_id = ?", String.class, d.id())).isEqualTo("CLEARED");
        verify(ports).clearAlert("anomaly|" + d.id() + "|-|icmp.rtt_avg_ms|HIGH");
    }

    @Test
    void skippedSeriesDoNotClearAnActiveAnomaly() {
        var d = new MonitorableDevice(UUID.randomUUID(), "rt-x", "10.0.0.9", "ROUTER", "LAB", null);
        when(ports.monitorableDevices()).thenReturn(List.of(d));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        for (int i = 0; i < 100; i++) store.record(d.id(), null, "icmp.rtt_avg_ms", "REAL", now.minus(Duration.ofMinutes(5L * i)), 3.0);
        when(ports.analyze(any())).thenReturn(new AnalysisResponse(List.of(found(d.id(), "WARNING", 40)), List.of()));
        service.analyze(d.id());
        when(ports.analyze(any())).thenReturn(new AnalysisResponse(List.of(),
                List.of(new PollingPorts.Skipped(d.id(), null, "icmp.rtt_avg_ms", "insufficient data"))));
        service.analyze(d.id());
        assertThat(jdbc.queryForObject("SELECT status FROM anomaly WHERE device_id = ?", String.class, d.id())).isEqualTo("ACTIVE");
        verify(ports, never()).clearAlert(any());
    }

    @Test
    void severityOnlyEscalates() {
        assertThat(AnomalyService.maxSeverity("HIGH", "WARNING")).isEqualTo("HIGH");
        assertThat(AnomalyService.maxSeverity("INFO", "CRITICAL")).isEqualTo("CRITICAL");
    }
}
