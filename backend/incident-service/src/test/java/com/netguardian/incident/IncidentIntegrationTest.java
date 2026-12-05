package com.netguardian.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.netguardian.common.security.NetGuardianSecurityAutoConfiguration;
import com.netguardian.incident.config.IncidentConfig.UserDirectory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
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

/** incident-service over HTTP against PostgreSQL 16; auth-service's directory is mocked. Skipped without Docker. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class IncidentIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final String SECRET = "integration-test-secret-0123456789abcdef";

    static final UUID OPERATOR = UUID.randomUUID();
    static final UUID OTHER_OPERATOR = UUID.randomUUID();
    static final UUID VIEWER = UUID.randomUUID();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=incident");
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> SECRET);
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("eureka.client.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean UserDirectory directory;

    @BeforeEach
    void users() {
        when(directory.find(any())).thenReturn(Optional.empty());
        when(directory.find(OPERATOR)).thenReturn(Optional.of(new UserDirectory.Entry(OPERATOR, "k.benali", "Karim Benali", true, List.of("NETWORK_OPERATOR"))));
        when(directory.find(OTHER_OPERATOR)).thenReturn(Optional.of(new UserDirectory.Entry(OTHER_OPERATOR, "l.dubois", "Lea Dubois", true, List.of("NETWORK_OPERATOR"))));
        when(directory.find(VIEWER)).thenReturn(Optional.of(new UserDirectory.Entry(VIEWER, "auditor", "Auditor", true, List.of("VIEWER"))));
    }

    static String token(UUID id, String username, String role) {
        var enc = new NimbusJwtEncoder(new ImmutableSecret<>(NetGuardianSecurityAutoConfiguration.hmacKey(SECRET)));
        var claims = JwtClaimsSet.builder().subject(id.toString()).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600))
                .claim("username", username).claim("roles", List.of(role)).build();
        return enc.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private ResultActions as(UUID id, String user, String role, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + token(id, user, role)).contentType(MediaType.APPLICATION_JSON));
    }

    private ResultActions op(MockHttpServletRequestBuilder req) throws Exception {
        return as(OPERATOR, "k.benali", "NETWORK_OPERATOR", req);
    }

    private ResultActions internal(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("X-Internal-Token", "internal-test-token").contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    @Test
    void manualIncidentLifecycle() throws Exception {
        JsonNode inc = body(op(post("/incidents").content("{\"title\":\"Core switch reboot loop\",\"severity\":\"HIGH\"}")).andExpect(status().isCreated()));
        String id = inc.get("id").asText();
        assertThat(inc.get("number").asLong()).isPositive();
        assertThat(inc.get("status").asText()).isEqualTo("OPEN");

        as(VIEWER, "auditor", "VIEWER", post("/incidents").content("{\"title\":\"x\",\"severity\":\"INFO\"}")).andExpect(status().isForbidden());

        op(post("/incidents/" + id + "/assign").content("{\"assigneeId\":\"" + VIEWER + "\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.title").value("Invalid assignee"));
        op(post("/incidents/" + id + "/assign").content("{\"assigneeId\":\"" + OPERATOR + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assignee.fullName").value("Karim Benali"));

        op(post("/incidents/" + id + "/status").content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value("Illegal transition"));
        op(post("/incidents/" + id + "/status").content("{\"status\":\"ACKNOWLEDGED\"}")).andExpect(status().isOk());
        op(post("/incidents/" + id + "/comments").content("{\"body\":\"Investigating the uplink.\"}")).andExpect(status().isCreated());

        // another operator may not resolve someone else's incident
        as(OTHER_OPERATOR, "l.dubois", "NETWORK_OPERATOR", post("/incidents/" + id + "/status").content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isForbidden());
        JsonNode resolved = body(op(post("/incidents/" + id + "/status").content("{\"status\":\"RESOLVED\",\"note\":\"Replaced SFP\"}")).andExpect(status().isOk()));
        assertThat(resolved.get("resolutionNote").asText()).isEqualTo("Replaced SFP");
        assertThat(resolved.get("resolvedAt").isNull()).isFalse();

        op(post("/incidents/" + id + "/status").content("{\"status\":\"CLOSED\"}")).andExpect(status().isOk());
        op(post("/incidents/" + id + "/comments").content("{\"body\":\"too late\"}")).andExpect(status().isConflict());

        JsonNode detail = body(op(get("/incidents/" + id)).andExpect(status().isOk()));
        List<String> types = new ArrayList<>();
        detail.get("timeline").forEach(e -> types.add(e.get("type").asText()));
        assertThat(types).containsExactly("CREATED", "ASSIGNED", "STATUS_CHANGED", "COMMENTED", "STATUS_CHANGED", "STATUS_CHANGED");
    }

    @Test
    void repeatedSignalsAreDeduplicatedAndAutoIncidentIsOpenedOnce() throws Exception {
        String device = UUID.randomUUID().toString();
        String signal = "{\"fingerprint\":\"" + device + "|icmp.loss_pct|RULE\",\"source\":\"RULE\",\"severity\":\"HIGH\","
                + "\"title\":\"Packet loss over 5 pct for 5 min\",\"deviceId\":\"" + device + "\",\"deviceName\":\"rt-lyon-01\","
                + "\"metricKey\":\"icmp.loss_pct\",\"observedValue\":11.5,\"thresholdValue\":5,\"autoIncident\":true,\"dataSource\":\"SIMULATED\"}";
        JsonNode first = body(internal(post("/internal/alerts").content(signal)).andExpect(status().isOk()));
        JsonNode second = body(internal(post("/internal/alerts").content(signal.replace("\"HIGH\"", "\"CRITICAL\""))).andExpect(status().isOk()));
        assertThat(second.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(second.get("occurrenceCount").asInt()).isEqualTo(2);
        assertThat(second.get("severity").asText()).isEqualTo("CRITICAL");
        assertThat(second.get("incidentId").asText()).isEqualTo(first.get("incidentId").asText());

        op(get("/internal/incidents/open-count").param("deviceId", device)).andExpect(status().isForbidden());
        assertThat(body(internal(get("/internal/incidents/open-count").param("deviceId", device))).asLong()).isEqualTo(1);

        // the condition clears → alert resolved and recorded on the incident timeline
        internal(post("/internal/alerts/{fp}/resolve", device + "|icmp.loss_pct|RULE")).andExpect(status().isNoContent());
        JsonNode inc = body(op(get("/incidents/" + first.get("incidentId").asText())));
        assertThat(inc.get("origin").asText()).isEqualTo("AUTOMATIC");
        assertThat(inc.get("title").asText()).isEqualTo("Packet loss over 5 pct for 5 min — rt-lyon-01");

        // an alert title that already names the device is not suffixed a second time
        String named = "{\"fingerprint\":\"" + device + "|status\",\"source\":\"STATUS\",\"severity\":\"CRITICAL\","
                + "\"title\":\"Device DOWN — rt-lyon-01\",\"deviceId\":\"" + device + "\",\"deviceName\":\"rt-lyon-01\",\"autoIncident\":true}";
        JsonNode down = body(internal(post("/internal/alerts").content(named)).andExpect(status().isOk()));
        assertThat(body(op(get("/incidents/" + down.get("incidentId").asText()))).get("title").asText()).isEqualTo("Device DOWN — rt-lyon-01");
        assertThat(inc.at("/alerts/0/status").asText()).isEqualTo("RESOLVED");
        assertThat(inc.get("timeline").findValuesAsText("type")).contains("ALERT_LINKED", "ALERT_RESOLVED");

        // a new occurrence after resolution opens a fresh alert
        JsonNode third = body(internal(post("/internal/alerts").content(signal)).andExpect(status().isOk()));
        assertThat(third.get("id").asText()).isNotEqualTo(first.get("id").asText());
    }

    @Test
    void alertActionsAndListingSemantics() throws Exception {
        String warn = body(internal(post("/internal/alerts").content(
                "{\"fingerprint\":\"a-warn\",\"source\":\"ANOMALY\",\"severity\":\"WARNING\",\"title\":\"w\",\"autoIncident\":false}"))).get("id").asText();
        internal(post("/internal/alerts").content(
                "{\"fingerprint\":\"a-crit\",\"source\":\"ANOMALY\",\"severity\":\"CRITICAL\",\"title\":\"c\",\"autoIncident\":false}")).andExpect(status().isOk());

        JsonNode page = body(op(get("/alerts").param("status", "FIRING").param("sort", "severity,asc")).andExpect(status().isOk()));
        assertThat(page.at("/content/0/severity").asText()).isEqualTo("CRITICAL");

        op(post("/alerts/" + warn + "/acknowledge")).andExpect(status().isOk()).andExpect(jsonPath("$.acknowledgedBy").value("k.benali"));
        op(post("/alerts/" + warn + "/acknowledge")).andExpect(status().isConflict());
        JsonNode inc = body(op(post("/alerts/" + warn + "/incident")).andExpect(status().isCreated()));
        assertThat(inc.get("origin").asText()).isEqualTo("MANUAL");
        op(post("/alerts/" + warn + "/incident")).andExpect(status().isConflict());

        // multi-status filter + semantic sorts + search
        JsonNode active = body(op(get("/incidents").param("status", "OPEN,ACKNOWLEDGED,IN_PROGRESS").param("sort", "severity,asc")).andExpect(status().isOk()));
        active.get("content").forEach(i -> assertThat(i.get("status").asText()).isIn("OPEN", "ACKNOWLEDGED", "IN_PROGRESS"));
        op(get("/incidents").param("sort", "durationSeconds,desc")).andExpect(status().isOk());
        op(get("/incidents").param("q", "INC-")).andExpect(status().isOk());
        op(get("/incidents/stats")).andExpect(status().isOk()).andExpect(jsonPath("$.bySeverity.WARNING").exists());
    }
}
