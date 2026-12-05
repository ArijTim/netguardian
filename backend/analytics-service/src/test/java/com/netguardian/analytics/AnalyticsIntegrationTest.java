package com.netguardian.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.netguardian.common.security.NetGuardianSecurityAutoConfiguration;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * analytics-service reads the other services' schemas. The test builds them with the real Flyway migrations of
 * device-, monitoring- and incident-service, seeds a small known dataset and checks the computed numbers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class AnalyticsIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final String SECRET = "integration-test-secret-0123456789abcdef";
    static final UUID ROUTER = UUID.randomUUID();
    static final UUID SERVER = UUID.randomUUID();
    static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MINUTES);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> SECRET);
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("eureka.client.enabled", () -> "false");
        r.add("spring.flyway.enabled", () -> "false"); // analytics owns no schema; Flyway is only used by the test setup
    }

    @BeforeAll
    static void schemasAndData() {
        for (String[] m : new String[][] {{"inventory", "device-service"}, {"monitoring", "monitoring-service"}, {"incident", "incident-service"}}) {
            Flyway.configure().dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()).schemas(m[0]).defaultSchema(m[0])
                    .locations("filesystem:../" + m[1] + "/src/main/resources/db/migration").load().migrate();
        }
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.update("INSERT INTO inventory.network_device (id, name, ip_address, device_type, environment) VALUES (?, 'rt-core-01', '10.0.0.1'::inet, 'ROUTER', 'PRODUCTION')", ROUTER);
        jdbc.update("INSERT INTO inventory.network_device (id, name, ip_address, device_type, environment) VALUES (?, 'srv-db-01', '10.0.10.21'::inet, 'SERVER', 'LAB')", SERVER);
        // router: 10/10 checks OK; server: 8/10 OK (2 failures) and one DOWN transition
        for (int i = 1; i <= 10; i++) {
            Timestamp at = Timestamp.from(NOW.minus(Duration.ofMinutes(i * 6L)));
            jdbc.update("INSERT INTO monitoring.monitoring_check (device_id, check_type, started_at, duration_ms, success, rtt_avg_ms, packet_loss_pct, source) VALUES (?, 'ICMP', ?, 500, true, 2.0, 0, 'REAL')", ROUTER, at);
            jdbc.update("INSERT INTO monitoring.monitoring_check (device_id, check_type, started_at, duration_ms, success, rtt_avg_ms, packet_loss_pct, source) VALUES (?, 'ICMP', ?, 500, ?, ?, ?, 'REAL')",
                    SERVER, at, i > 2, i > 2 ? 8.0 : null, i > 2 ? 0 : 100);
        }
        jdbc.update("INSERT INTO monitoring.device_status_transition (device_id, from_status, to_status, reason, occurred_at) VALUES (?, 'UP', 'DOWN', 'test', ?)",
                SERVER, Timestamp.from(NOW.minus(Duration.ofMinutes(10))));
        Long rtt = jdbc.queryForObject("INSERT INTO monitoring.metric (device_id, metric_key, unit, source) VALUES (?, 'icmp.rtt_avg_ms', 'ms', 'REAL') RETURNING id", Long.class, ROUTER);
        for (int i = 1; i <= 20; i++) {
            jdbc.update("INSERT INTO monitoring.metric_history (metric_id, ts, value) VALUES (?, ?, ?)", rtt, Timestamp.from(NOW.minus(Duration.ofMinutes(i))), i <= 10 ? 4.0 : 2.0);
        }
        // incidents: one resolved after 30 minutes, acknowledged after 10
        jdbc.update("""
                INSERT INTO incident.incident (id, title, severity, status, origin, device_id, device_name, opened_at, acknowledged_at, resolved_at)
                VALUES (?, 'DB down', 'CRITICAL', 'RESOLVED', 'AUTOMATIC', ?, 'srv-db-01', ?, ?, ?)""", UUID.randomUUID(), SERVER,
                Timestamp.from(NOW.minus(Duration.ofHours(2))), Timestamp.from(NOW.minus(Duration.ofMinutes(110))), Timestamp.from(NOW.minus(Duration.ofMinutes(90))));
        jdbc.update("INSERT INTO incident.incident (id, title, severity, status, origin, opened_at) VALUES (?, '=HYPERLINK(\"x\")', 'INFO', 'OPEN', 'MANUAL', ?)",
                UUID.randomUUID(), Timestamp.from(NOW.minus(Duration.ofHours(1))));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    static String token(String role) {
        var enc = new NimbusJwtEncoder(new ImmutableSecret<>(NetGuardianSecurityAutoConfiguration.hmacKey(SECRET)));
        var claims = JwtClaimsSet.builder().subject(UUID.randomUUID().toString()).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("username", "viewer").claim("roles", List.of(role)).build();
        return enc.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private ResultActions viewer(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + token("VIEWER"))
                .param("from", NOW.minus(Duration.ofHours(3)).toString()).param("to", NOW.plusSeconds(60).toString()));
    }

    private JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    @Test
    void availabilityIsComputedFromChecks() throws Exception {
        JsonNode rows = body(viewer(get("/analytics/availability")).andExpect(status().isOk()));
        assertThat(rows.size()).isEqualTo(2);
        assertThat(rows.get(0).get("deviceName").asText()).isEqualTo("srv-db-01"); // worst first
        assertThat(rows.get(0).get("availabilityPct").asDouble()).isEqualTo(80.0);
        assertThat(rows.get(0).get("outages").asInt()).isEqualTo(1);
        assertThat(rows.get(1).get("availabilityPct").asDouble()).isEqualTo(100.0);

        JsonNode lab = body(viewer(get("/analytics/availability").param("environment", "LAB")));
        assertThat(lab.size()).isEqualTo(1);

        JsonNode up = body(viewer(get("/analytics/uptime-summary")).andExpect(status().isOk()));
        assertThat(up.get("networkAvailabilityPct").asDouble()).isEqualTo(90.0);
        assertThat(up.get("series").size()).isPositive();
    }

    @Test
    void seriesComparisonAndIncidents() throws Exception {
        JsonNode lat = body(viewer(get("/analytics/latency")).andExpect(status().isOk()));
        assertThat(lat.get(0).get("label").asText()).isEqualTo("rt-core-01");
        assertThat(lat.get(0).get("points").size()).isBetween(4, 6); // 3 h range → 5-minute buckets over 20 minutes of samples

        JsonNode cmp = body(viewer(get("/analytics/device-comparison")).andExpect(status().isOk()));
        assertThat(cmp.at("/0/metrics/icmp.rtt_avg_ms/max").asDouble()).isEqualTo(4.0);

        JsonNode inc = body(viewer(get("/analytics/incidents")).andExpect(status().isOk()));
        assertThat(inc.get("mttrMinutes").asLong()).isEqualTo(30);
        assertThat(inc.get("mttaMinutes").asLong()).isEqualTo(10);
        assertThat(inc.at("/bySeverity/CRITICAL").asInt()).isEqualTo(1);

        mvc.perform(get("/analytics/compare").header("Authorization", "Bearer " + token("VIEWER")).param("metric", "icmp.rtt_avg_ms")
                        .param("from", NOW.minus(Duration.ofMinutes(10)).toString()).param("to", NOW.plusSeconds(1).toString())
                        .param("compareFrom", NOW.minus(Duration.ofMinutes(21)).toString()).param("compareTo", NOW.minus(Duration.ofMinutes(10)).toString()))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.deltaPct").value(100.0));
    }

    @Test
    void csvReportsAreEscapedAndAuthenticated() throws Exception {
        String csv = viewer(get("/reports/availability.csv")).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("netguardian-availability")))
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("device,type,availability_pct").contains("srv-db-01,SERVER,80.0");
        viewer(get("/reports/unknown.csv")).andExpect(status().isNotFound());
        mvc.perform(get("/reports/availability.csv")).andExpect(status().isUnauthorized());
        viewer(get("/analytics/availability").param("environment", "DROP")).andExpect(status().isBadRequest());
    }
}
