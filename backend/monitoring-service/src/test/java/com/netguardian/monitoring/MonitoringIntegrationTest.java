package com.netguardian.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.netguardian.common.security.NetGuardianSecurityAutoConfiguration;
import com.netguardian.monitoring.config.MonitoringConfiguration.Siblings;
import com.netguardian.monitoring.service.MetricStore;
import com.netguardian.monitoring.web.Dtos.IncidentSummary;
import com.netguardian.monitoring.web.Dtos.SiblingDevice;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** monitoring-service over HTTP on PostgreSQL 16 (partitioned history); device/incident services are stubbed. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class MonitoringIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final String SECRET = "integration-test-secret-0123456789abcdef";

    static final UUID UP_DEV = UUID.randomUUID();
    static final UUID DOWN_DEV = UUID.randomUUID();
    static final UUID LAB_DEV = UUID.randomUUID();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=monitoring");
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> SECRET);
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("eureka.client.enabled", () -> "false");
        r.add("netguardian.polling.enabled", () -> "false");
        r.add("netguardian.anomaly.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired MetricStore store;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Siblings siblings;

    @BeforeEach
    void stubs() {
        Instant old = Instant.now().minus(Duration.ofDays(30));
        when(siblings.devices()).thenReturn(Optional.of(List.of(
                new SiblingDevice(UP_DEV, "rt-core-01", "ROUTER", "UP", "PRODUCTION", true, old),
                new SiblingDevice(DOWN_DEV, "ap-floor-3", "ACCESS_POINT", "DOWN", "PRODUCTION", true, old),
                new SiblingDevice(LAB_DEV, "lab-router-1", "ROUTER", "UP", "LAB", true, old))));
        when(siblings.incidentSummary(any())).thenReturn(Optional.of(new IncidentSummary(2, 0, true, Map.of("CRITICAL", 1L, "HIGH", 0L, "WARNING", 1L, "INFO", 0L))));
        when(siblings.interfaces(any())).thenReturn(Optional.of(List.of()));
    }

    static String token(String role) {
        var enc = new NimbusJwtEncoder(new ImmutableSecret<>(NetGuardianSecurityAutoConfiguration.hmacKey(SECRET)));
        var claims = JwtClaimsSet.builder().subject(UUID.randomUUID().toString()).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("username", role.toLowerCase()).claim("roles", List.of(role)).build();
        return enc.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private ResultActions as(String role, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + token(role)).contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    private void check(UUID device, Instant at, boolean ok, Double rtt) {
        jdbc.update("INSERT INTO monitoring_check (device_id, check_type, started_at, duration_ms, success, packets_sent, packets_received, rtt_avg_ms, source) "
                + "VALUES (?, 'ICMP', ?, 800, ?, 4, ?, ?, 'SIMULATED')", device, java.sql.Timestamp.from(at), ok, ok ? 4 : 0, rtt);
    }

    @Test
    void configurationUsesOptimisticLocking() throws Exception {
        UUID dev = UUID.randomUUID();
        JsonNode cfg = body(as("VIEWER", get("/monitoring/devices/" + dev + "/config")).andExpect(status().isOk()));
        assertThat(cfg.get("version").asInt()).isZero();
        assertThat(cfg.get("failureThreshold").asInt()).isEqualTo(3);

        String body = cfg.toString().replace("\"icmpIntervalS\":60", "\"icmpIntervalS\":30");
        as("VIEWER", put("/monitoring/devices/" + dev + "/config").content(body)).andExpect(status().isForbidden());
        as("NETWORK_ADMIN", put("/monitoring/devices/" + dev + "/config").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.icmpIntervalS").value(30));
        as("NETWORK_ADMIN", put("/monitoring/devices/" + dev + "/config").content(body)).andExpect(status().isConflict()); // stale version 0
        as("NETWORK_ADMIN", put("/monitoring/devices/" + dev + "/config").content(body.replace("\"icmpIntervalS\":30", "\"icmpIntervalS\":5").replace("\"version\":0", "\"version\":1")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("icmpIntervalS"));
    }

    @Test
    void rulesCrud() throws Exception {
        String rule = "{\"name\":\"Latency\",\"metricKey\":\"icmp.rtt_avg_ms\",\"comparator\":\"GT\",\"threshold\":150,\"sustainS\":300,\"severity\":\"WARNING\",\"autoIncident\":false,\"enabled\":true}";
        String id = body(as("NETWORK_ADMIN", post("/monitoring/rules").content(rule)).andExpect(status().isCreated())).get("id").asText();
        as("NETWORK_ADMIN", post("/monitoring/rules").content(rule)).andExpect(status().isConflict());
        as("NETWORK_ADMIN", post("/monitoring/rules").content(rule.replace("Latency", "X").replace("icmp.rtt_avg_ms", "made.up"))).andExpect(status().isBadRequest());
        as("NETWORK_OPERATOR", post("/monitoring/rules").content(rule.replace("Latency", "Y"))).andExpect(status().isForbidden());
        as("NETWORK_ADMIN", put("/monitoring/rules/" + id).content(rule.replace("150", "200"))).andExpect(status().isOk()).andExpect(jsonPath("$.threshold").value(200.0));
        as("VIEWER", get("/monitoring/rules")).andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Latency"));
        as("NETWORK_ADMIN", delete("/monitoring/rules/" + id)).andExpect(status().isNoContent());
    }

    @Test
    void seriesAndAggregatesComeFromStoredSamples() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        for (int i = 0; i < 30; i++) {
            store.record(UP_DEV, null, "icmp.rtt_avg_ms", "SIMULATED", now.minus(Duration.ofMinutes(i)), 2.0 + i % 3);
            store.record(DOWN_DEV, null, "icmp.rtt_avg_ms", "SIMULATED", now.minus(Duration.ofMinutes(i)), 10.0);
        }
        JsonNode series = body(as("VIEWER", get("/monitoring/metrics").param("deviceId", UP_DEV.toString()).param("keys", "icmp.rtt_avg_ms,cpu.util_pct")
                .param("from", now.minus(Duration.ofHours(1)).toString()).param("to", now.plusSeconds(60).toString())).andExpect(status().isOk()));
        assertThat(series.get(0).get("points").size()).isBetween(25, 31);
        assertThat(series.get(0).get("source").asText()).isEqualTo("SIMULATED");
        assertThat(series.get(0).get("resolution").asText()).isEqualTo("raw");
        assertThat(series.get(1).get("points").size()).isZero(); // no CPU samples → empty, not invented

        JsonNode max = body(as("VIEWER", get("/monitoring/metrics/aggregate").param("keys", "icmp.rtt_avg_ms").param("agg", "max")
                .param("from", now.minus(Duration.ofHours(1)).toString()).param("to", now.plusSeconds(60).toString())).andExpect(status().isOk()));
        assertThat(max.at("/0/points/0/value").asDouble()).isEqualTo(10.0);

        as("VIEWER", get("/monitoring/metrics/aggregate").param("keys", "icmp.rtt_avg_ms").param("agg", "median")).andExpect(status().isBadRequest());
        as("VIEWER", get("/monitoring/metrics").param("keys", "icmp.rtt_avg_ms")).andExpect(status().isBadRequest());
    }

    @Test
    void overviewAndHealthReflectRealChecks() throws Exception {
        as("VIEWER", get("/monitoring/health")).andExpect(status().isOk());
        Instant now = Instant.now();
        for (int i = 0; i < 10; i++) {
            check(UP_DEV, now.minus(Duration.ofMinutes(i + 1)), true, 1.5);
            check(DOWN_DEV, now.minus(Duration.ofMinutes(i + 1)), i >= 5, i >= 5 ? 3.0 : null); // down for the last 5 minutes
        }
        jdbc.update("INSERT INTO device_status_transition (device_id, from_status, to_status, reason, occurred_at) VALUES (?, 'UP', 'DOWN', '3 consecutive ICMP checks failed', ?)",
                DOWN_DEV, java.sql.Timestamp.from(now.minus(Duration.ofMinutes(4))));

        JsonNode o = body(as("VIEWER", get("/monitoring/overview").param("from", now.minus(Duration.ofHours(1)).toString()).param("to", now.toString()))
                .andExpect(status().isOk()));
        assertThat(o.at("/totalDevices/value").asInt()).isEqualTo(3);
        assertThat(o.at("/devicesDown/value").asInt()).isEqualTo(1);
        assertThat(o.at("/devicesDown/status").asText()).isEqualTo("critical");
        assertThat(o.at("/avgAvailabilityPct/value").asDouble()).isEqualTo(75.0); // (100 + 50) / 2 devices with checks
        assertThat(o.at("/activeIncidents/value").asInt()).isEqualTo(2);
        assertThat(o.at("/alertsBySeverity/CRITICAL").asInt()).isEqualTo(1);

        JsonNode lab = body(as("VIEWER", get("/monitoring/overview").param("environment", "LAB")).andExpect(status().isOk()));
        assertThat(lab.at("/totalDevices/value").asInt()).isEqualTo(1);

        as("VIEWER", get("/monitoring/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));
        JsonNode avail = body(as("VIEWER", get("/monitoring/metrics/aggregate").param("keys", "availability_pct")
                .param("from", now.minus(Duration.ofHours(1)).toString()).param("to", now.toString())).andExpect(status().isOk()));
        assertThat(avail.at("/0/points").size()).isPositive();
        JsonNode tr = body(as("VIEWER", get("/monitoring/transitions")).andExpect(status().isOk()));
        assertThat(tr.get(0).get("deviceName").asText()).isEqualTo("ap-floor-3");

        jdbc.update("INSERT INTO device_monitoring_state (device_id, status, consecutive_failures, last_rtt_ms, last_loss_pct) VALUES (?, 'DOWN', 5, 3.25, 100)", DOWN_DEV);
        as("VIEWER", get("/monitoring/devices/" + DOWN_DEV + "/state")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lastRttMs").value(3.25)).andExpect(jsonPath("$.availabilityPct24h").value(50.0));
        as("VIEWER", get("/monitoring/states")).andExpect(status().isOk());
        JsonNode checks = body(as("VIEWER", get("/monitoring/devices/" + UP_DEV + "/checks")).andExpect(status().isOk()));
        assertThat(checks.get("totalElements").asInt()).isEqualTo(10);
        assertThat(checks.at("/content/0/rttAvgMs").asDouble()).isEqualTo(1.5);

        JsonNode summary = body(mvc.perform(get("/internal/monitoring/summary").header("X-Internal-Token", "internal-test-token")).andExpect(status().isOk()));
        assertThat(summary.size()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void unfinishedEnginesAnswerHonestly() throws Exception {
        // no device-service in this test → the on-demand poll reports a dependency failure instead of pretending
        as("NETWORK_OPERATOR", post("/monitoring/devices/" + UP_DEV + "/poll-now")).andExpect(status().isBadGateway());
        as("VIEWER", post("/monitoring/devices/" + UP_DEV + "/poll-now")).andExpect(status().isForbidden());
        as("NETWORK_ADMIN", post("/monitoring/anomalies/analyze")).andExpect(status().isBadGateway()); // analyzer unreachable here
        as("NETWORK_OPERATOR", post("/monitoring/anomalies/analyze")).andExpect(status().isForbidden());
        as("VIEWER", get("/monitoring/anomalies")).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void streamIsServerSentEvents() throws Exception {
        mvc.perform(get("/monitoring/stream").header("Authorization", "Bearer " + token("VIEWER")).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted());
        mvc.perform(get("/monitoring/stream")).andExpect(status().isUnauthorized());
    }

    @Test
    void purgeRemovesEverythingForADevice() throws Exception {
        UUID dev = UUID.randomUUID();
        store.record(dev, null, "cpu.util_pct", "REAL", Instant.now(), 12);
        check(dev, Instant.now(), true, 1.0);
        mvc.perform(delete("/internal/monitoring/devices/" + dev).header("X-Internal-Token", "internal-test-token")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric WHERE device_id = ?", Long.class, dev)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM monitoring_check WHERE device_id = ?", Long.class, dev)).isZero();
    }
}
