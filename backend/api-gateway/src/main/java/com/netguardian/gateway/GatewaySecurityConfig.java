package com.netguardian.gateway;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/**
 * Edge security: the gateway rejects unauthenticated API calls before they reach a service (each service
 * re-validates the JWT anyway — defence in depth), applies CORS once, rate-limits per client IP and makes
 * sure /internal/** can never be reached from outside.
 */
@Configuration
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Bean
    ReactiveJwtDecoder jwtDecoder(GatewayProperties props) {
        String secret = props.jwtSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes");
        }
        return NimbusReactiveJwtDecoder.withSecretKey(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .cors(Customizer.withDefaults())
                .authorizeExchange(e -> e
                        .pathMatchers(HttpMethod.OPTIONS).permitAll()
                        .pathMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/register").permitAll()
                        .pathMatchers("/api/**").authenticated()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint((ex, err) -> problem(ex.getResponse(), HttpStatus.UNAUTHORIZED, "Missing or invalid access token")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((ex, err) -> problem(ex.getResponse(), HttpStatus.UNAUTHORIZED, "Authentication required"))
                        .accessDeniedHandler((ex, err) -> problem(ex.getResponse(), HttpStatus.FORBIDDEN, "Access denied")))
                .build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(GatewayProperties props) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(props.corsAllowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Request-Id"));
        cors.setExposedHeaders(List.of("X-Request-Id", "Retry-After"));
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    /** Runs before security: request id, path hardening, rate limiting. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    WebFilter edgeFilter(GatewayProperties props) {
        TokenBucketRateLimiter general = new TokenBucketRateLimiter(props.rateLimitPerMinute());
        TokenBucketRateLimiter login = new TokenBucketRateLimiter(props.loginRateLimitPerMinute());
        return (exchange, chain) -> {
            var request = exchange.getRequest();
            String rawPath = request.getURI().getRawPath();
            String lower = rawPath.toLowerCase(Locale.ROOT);
            // /internal/** is service-to-service only; also refuse traversal / encoded separators that could reach it after StripPrefix.
            if (lower.contains("/internal") || lower.contains("..") || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) {
                return problem(exchange.getResponse(), HttpStatus.NOT_FOUND, "No such endpoint");
            }
            String ip = clientIp(request.getRemoteAddress() == null ? null : request.getRemoteAddress().getAddress().getHostAddress(),
                    request.getHeaders().getFirst("X-Forwarded-For"), props.trustedProxies());
            boolean isLogin = HttpMethod.POST.equals(request.getMethod()) && rawPath.startsWith("/api/auth/login");
            TokenBucketRateLimiter limiter = isLogin ? login : general;
            if (rawPath.startsWith("/api/") && !limiter.tryAcquire((isLogin ? "login:" : "api:") + ip)) {
                exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(limiter.retryAfterSeconds()));
                return problem(exchange.getResponse(), HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded, retry later");
            }
            String requestId = request.getHeaders().getFirst("X-Request-Id");
            if (requestId == null || !SAFE_REQUEST_ID.matcher(requestId).matches()) requestId = UUID.randomUUID().toString();
            String id = requestId;
            exchange.getResponse().getHeaders().set("X-Request-Id", id);
            return chain.filter(exchange.mutate().request(r -> r.headers(h -> h.set("X-Request-Id", id))).build());
        };
    }

    /**
     * Rate-limit key. X-Forwarded-For is honoured only when the direct peer is a configured trusted proxy (the bundled
     * nginx front end, and the optional TLS proxy in front of it). Entries are read right to left, skipping trusted
     * proxies: the first other address is the one the outermost trusted proxy saw. Entries further left were written
     * by the client and could be forged.
     */
    static String clientIp(String peer, String forwardedFor, List<String> trustedProxies) {
        if (peer == null) return "unknown";
        if (forwardedFor == null || !trustedProxies.contains(peer)) return peer;
        String[] hops = forwardedFor.split(",");
        String candidate = peer;
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (hop.isEmpty()) break;
            candidate = hop;
            if (!trustedProxies.contains(hop)) break;
        }
        return candidate;
    }

    static Mono<Void> problem(ServerHttpResponse response, HttpStatus status, String detail) {
        response.setStatusCode(status);
        response.getHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        String body = "{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase() + "\",\"status\":" + status.value()
                + ",\"detail\":\"" + detail + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
