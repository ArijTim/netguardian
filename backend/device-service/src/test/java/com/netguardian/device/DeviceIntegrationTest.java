package com.netguardian.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.netguardian.common.security.NetGuardianSecurityAutoConfiguration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * device-service over HTTP against PostgreSQL 16 (Flyway + JPA validation + inet/cidr/macaddr handling + security).
 * The Python collector and sibling services are not running: calls to them must degrade cleanly. Skipped without Docker.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class DeviceIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");
    static final String SECRET = "integration-test-secret-0123456789abcdef";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=inventory&stringtype=unspecified");
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> SECRET);
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("netguardian.credentials.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("netguardian.services.collector-url", () -> "http://127.0.0.1:9"); // nothing listens: collector "down"
        r.add("netguardian.services.timeout-seconds", () -> "2");
        r.add("eureka.client.enabled", () -> "false");
        r.add("spring.cloud.discovery.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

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

    private String device(String name, String ip, String type) {
        return """
                {"name":"%s","ipAddress":"%s","type":"%s","environment":"PRODUCTION","monitoringEnabled":true,"macAddress":"02:42:ac:11:00:02"}"""
                .formatted(name, ip, type);
    }

    @Test
    void deviceLifecycleWithNetworkTypes() throws Exception {
        JsonNode created = body(as("NETWORK_ADMIN", post("/devices").content(device("rt-test-01", "10.9.0.1", "ROUTER"))).andExpect(status().isCreated()));
        String id = created.get("id").asText();
        assertThat(created.get("status").asText()).isEqualTo("UNKNOWN");
        assertThat(created.get("macAddress").asText()).isEqualTo("02:42:ac:11:00:02");

        // duplicate IP → 409 with field error
        as("NETWORK_ADMIN", post("/devices").content(device("rt-test-02", "10.9.0.1", "ROUTER")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errors[0].field").value("ipAddress"));
        // invalid IP → 400 validation
        as("NETWORK_ADMIN", post("/devices").content(device("rt-bad", "10.9.0.300", "ROUTER"))).andExpect(status().isBadRequest());

        // update with stale version → 409
        as("NETWORK_ADMIN", put("/devices/" + id).content(device("rt-test-01", "10.9.0.1", "ROUTER").replace("}", ",\"version\":99}")))
                .andExpect(status().isConflict());
        as("NETWORK_ADMIN", put("/devices/" + id).content(device("rt-test-01b", "10.9.0.1", "ROUTER").replace("}", ",\"version\":0}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("rt-test-01b"));

        as("VIEWER", get("/devices/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.interfaceCount").value(0));
        as("VIEWER", delete("/devices/" + id)).andExpect(status().isForbidden());
        as("NETWORK_ADMIN", delete("/devices/" + id)).andExpect(status().isNoContent());
        as("VIEWER", get("/devices/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void listingSortsIpNumericallyAndSearchesByPrefix() throws Exception {
        as("ADMIN", post("/devices").content(device("sort-a", "10.20.0.9", "SERVER"))).andExpect(status().isCreated());
        as("ADMIN", post("/devices").content(device("sort-b", "10.20.0.10", "SERVER"))).andExpect(status().isCreated());
        as("ADMIN", post("/devices").content(device("sort-c", "10.20.0.100", "SERVER"))).andExpect(status().isCreated());
        JsonNode page = body(as("VIEWER", get("/devices").param("q", "10.20.0.").param("sort", "ipAddress,asc")).andExpect(status().isOk()));
        assertThat(page.get("totalElements").asInt()).isEqualTo(3);
        assertThat(page.at("/content/0/ipAddress").asText()).isEqualTo("10.20.0.9");   // numeric, not text order
        assertThat(page.at("/content/2/ipAddress").asText()).isEqualTo("10.20.0.100");
        as("VIEWER", get("/devices").param("sort", "status,asc")).andExpect(status().isOk());
        as("VIEWER", get("/devices").param("sort", "site,desc")).andExpect(status().isOk());
    }

    @Test
    void credentialSecretsAreWriteOnly() throws Exception {
        String req = """
                {"name":"lab-v3","snmpVersion":"V3","v3Username":"ng-poller","securityLevel":"AUTH_PRIV",
                 "authProtocol":"SHA256","authKey":"auth-secret-123","privProtocol":"AES128","privKey":"priv-secret-456"}""";
        var res = as("NETWORK_ADMIN", post("/credentials").content(req)).andExpect(status().isCreated());
        String raw = res.andReturn().getResponse().getContentAsString();
        assertThat(raw).doesNotContain("auth-secret-123").doesNotContain("priv-secret-456");
        String id = json.readTree(raw).get("id").asText();
        assertThat(json.readTree(raw).get("hasPrivKey").asBoolean()).isTrue();

        // operators cannot even list credentials
        as("NETWORK_OPERATOR", get("/credentials")).andExpect(status().isForbidden());
        // v3 key too short
        as("NETWORK_ADMIN", post("/credentials").content(req.replace("lab-v3", "short").replace("auth-secret-123", "short")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("authKey"));

        // internal consumers (monitoring) get the decrypted value with the internal token only
        mvc.perform(get("/internal/credentials/" + id + "/secret")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/credentials/" + id + "/secret").header("X-Internal-Token", "internal-test-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.authKey").value("auth-secret-123"));
    }

    @Test
    void discoveryIsLimitedToAuthorizedPrivateRanges() throws Exception {
        as("NETWORK_ADMIN", post("/authorized-networks").content("{\"cidr\":\"192.168.77.0/24\",\"description\":\"lab\"}")).andExpect(status().isForbidden());
        as("ADMIN", post("/authorized-networks").content("{\"cidr\":\"8.8.8.0/24\",\"description\":\"public\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.title").value("Public range refused"));
        as("ADMIN", post("/authorized-networks").content("{\"cidr\":\"192.168.77.0/24\",\"description\":\"lab\"}")).andExpect(status().isCreated());

        as("NETWORK_ADMIN", post("/discovery/jobs").content("{\"cidr\":\"192.168.78.0/24\",\"useSnmp\":false}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.title").value("Range not authorized"));
        as("NETWORK_ADMIN", post("/discovery/jobs").content("{\"cidr\":\"192.168.0.0/16\",\"useSnmp\":false}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.title").value("Range too large"));

        // inside the approved range: accepted, but the collector is down → job recorded as FAILED, not left hanging
        as("NETWORK_ADMIN", post("/discovery/jobs").content("{\"cidr\":\"192.168.77.0/25\",\"useSnmp\":false,\"rateLimitPps\":500}"))
                .andExpect(status().isBadRequest()); // rate above the allowed maximum is a validation error
        JsonNode job = body(as("NETWORK_ADMIN", post("/discovery/jobs").content("{\"cidr\":\"192.168.77.0/25\",\"useSnmp\":false}")).andExpect(status().isAccepted()));
        assertThat(job.get("status").asText()).isEqualTo("FAILED");
        assertThat(job.get("totalHosts").asInt()).isEqualTo(126);
    }

    @Test
    void connectivityTestReportsCollectorOutageAsBadGateway() throws Exception {
        String id = body(as("ADMIN", post("/devices").content(device("probe-me", "10.30.0.1", "SERVER")))).get("id").asText();
        as("NETWORK_OPERATOR", post("/devices/" + id + "/connectivity-test"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.title").value("Collector unavailable"));
    }

    @Test
    void topologyAndInternalStatusUpdates() throws Exception {
        String a = body(as("ADMIN", post("/devices").content(device("topo-a", "10.40.0.1", "ROUTER")))).get("id").asText();
        String b = body(as("ADMIN", post("/devices").content(device("topo-b", "10.40.0.2", "SWITCH")))).get("id").asText();
        as("NETWORK_ADMIN", post("/topology/links").content("{\"sourceDeviceId\":\"%s\",\"targetDeviceId\":\"%s\",\"linkType\":\"FIBER\",\"bandwidthBps\":10000000000}".formatted(a, b)))
                .andExpect(status().isCreated());
        as("NETWORK_ADMIN", post("/topology/links").content("{\"sourceDeviceId\":\"%s\",\"targetDeviceId\":\"%s\",\"linkType\":\"FIBER\"}".formatted(b, a)))
                .andExpect(status().isConflict());

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/internal/devices/" + b + "/status")
                        .header("X-Internal-Token", "internal-test-token").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DOWN\",\"lastStatusChange\":\"2026-12-01T10:00:00Z\"}"))
                .andExpect(status().isNoContent());
        JsonNode topo = body(as("VIEWER", get("/topology")).andExpect(status().isOk()));
        JsonNode link = null;
        for (JsonNode l : topo.get("links")) if (l.get("sourceDeviceId").asText().equals(a)) link = l;
        assertThat(link).isNotNull();
        assertThat(link.get("status").asText()).isEqualTo("DOWN");
    }
}
