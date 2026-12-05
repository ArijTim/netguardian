package com.netguardian.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Full stack against PostgreSQL 16: Flyway migrations + JPA mapping validation + HTTP security. Skipped without Docker. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class AuthIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    static final String ADMIN_PW = "bootstrap-admin-2026";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl() + "&currentSchema=auth".replaceFirst("^&", PG.getJdbcUrl().contains("?") ? "&" : "?"));
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("netguardian.security.jwt-secret", () -> "integration-test-secret-0123456789abcdef");
        r.add("netguardian.security.internal-token", () -> "internal-test-token");
        r.add("netguardian.auth.admin.password", () -> ADMIN_PW);
        r.add("netguardian.services.audit-sources", () -> "");
        r.add("eureka.client.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private String login(String user, String pw) throws Exception {
        var res = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + user + "\",\"password\":\"" + pw + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    @Test
    void adminIsBootstrappedAndCanManageUsers() throws Exception {
        String token = login("admin", ADMIN_PW);
        mvc.perform(get("/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roles[0]").value("ADMIN"));
        mvc.perform(get("/users").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].username").exists());
        mvc.perform(get("/audit").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].service").value("auth"));
    }

    @Test
    void registeredUsersAreViewersAndCannotAdminister() throws Exception {
        var res = mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"viewer.one\",\"email\":\"viewer.one@example.test\",\"fullName\":\"Viewer One\",\"password\":\"viewer-pass-2026\"}"))
                .andExpect(status().isCreated()).andReturn();
        JsonNode body = json.readTree(res.getResponse().getContentAsString());
        assertThat(body.at("/user/roles/0").asText()).isEqualTo("VIEWER");
        String token = body.get("accessToken").asText();
        mvc.perform(get("/users").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        mvc.perform(get("/users/assignable").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
    }

    @Test
    void validationErrorsUseProblemDetails() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"x\",\"email\":\"nope\",\"fullName\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation failed"))
                .andExpect(jsonPath("$.errors").isArray());
    }

    @Test
    void accountLocksAfterRepeatedFailures() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"lock.me\",\"email\":\"lock.me@example.test\",\"fullName\":\"Lock Me\",\"password\":\"right-pass-2026\"}"))
                .andExpect(status().isCreated());
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"lock.me\",\"password\":\"bad\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"lock.me\",\"password\":\"right-pass-2026\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.title").value("Account locked"));
    }

    @Test
    void protectedEndpointsNeedAToken() throws Exception {
        mvc.perform(get("/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/audit").param("from", "2020-01-01T00:00:00Z").param("to", "2030-01-01T00:00:00Z"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/audit").header("X-Internal-Token", "internal-test-token")
                        .param("from", "2020-01-01T00:00:00Z").param("to", "2030-01-01T00:00:00Z"))
                .andExpect(status().isOk());
    }
}
