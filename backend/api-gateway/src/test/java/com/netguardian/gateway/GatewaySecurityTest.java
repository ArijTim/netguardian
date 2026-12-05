package com.netguardian.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;

/** Edge rules, without any backend running (routes resolve to no instance → 503 once security passes). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "netguardian.gateway.jwt-secret=test-secret-test-secret-test-secret-42",
        "eureka.client.enabled=false",
        "netguardian.gateway.login-rate-limit-per-minute=3",
})
@AutoConfigureWebTestClient
class GatewaySecurityTest {

    @Autowired
    WebTestClient client;

    @Test
    void apiRequiresToken() {
        client.get().uri("/api/devices").exchange().expectStatus().isUnauthorized()
                .expectHeader().contentType("application/problem+json");
    }

    @Test
    void invalidTokenIsRejected() {
        client.get().uri("/api/devices").header("Authorization", "Bearer not-a-jwt").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void internalPathsAreNeverExposed() {
        client.get().uri("/api/internal/devices/monitorable").exchange().expectStatus().isNotFound();
        client.get().uri("/api/devices/..%2Finternal/x").exchange().expectStatus().isNotFound();
    }

    @Test
    void loginIsPublicButRateLimited() {
        // permitted by security → reaches routing (no auth-service instance in this test → 503)
        for (int i = 0; i < 3; i++) {
            client.post().uri("/api/auth/login").bodyValue("{}").header("Content-Type", "application/json")
                    .exchange().expectStatus().value(s -> org.assertj.core.api.Assertions.assertThat(s).isNotIn(401, 403, 429));
        }
        client.post().uri("/api/auth/login").bodyValue("{}").header("Content-Type", "application/json")
                .exchange().expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS).expectHeader().exists("Retry-After");
    }

    @Test
    void unknownNonApiPathsAreDenied() {
        client.get().uri("/somewhere").exchange().expectStatus().value(s -> org.assertj.core.api.Assertions.assertThat(s).isIn(401, 403));
    }
}
