package com.netguardian.incident.config;

import com.netguardian.common.client.InternalClients;
import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.common.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Configuration
public class IncidentConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @LoadBalanced
    RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }

    /** Assignee lookup in auth-service. An interface so tests can replace it. */
    public interface UserDirectory {
        record Entry(UUID id, String username, String fullName, boolean enabled, List<String> roles) {
            public boolean canOwnIncidents() {
                return enabled && roles.stream().anyMatch(r -> !r.equals("VIEWER"));
            }
        }

        Optional<Entry> find(UUID id);
    }

    @Component
    static class RestUserDirectory implements UserDirectory {
        private final RestClient client;

        RestUserDirectory(RestClient.Builder lb, NetGuardianSecurityProperties security, @Value("${netguardian.services.auth-service}") String url) {
            this.client = InternalClients.create(lb, url, security.getInternalToken(), Duration.ofSeconds(3));
        }

        @Override
        public Optional<Entry> find(UUID id) {
            try {
                return Optional.ofNullable(client.get().uri("/internal/users/{id}", id).retrieve().body(Entry.class));
            } catch (HttpClientErrorException.NotFound e) {
                return Optional.empty();
            } catch (RestClientException | IllegalStateException e) {
                // IllegalStateException = the load balancer has no registered auth-service instance (yet)
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Directory unavailable", "auth-service could not be reached to verify the assignee.");
            }
        }
    }
}
