package com.netguardian.auth.config;

import com.netguardian.auth.domain.Repositories.RoleRepository;
import com.netguardian.auth.domain.Repositories.UserRepository;
import com.netguardian.auth.domain.User;
import com.netguardian.auth.service.PasswordPolicy;
import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.NetGuardianSecurityAutoConfiguration;
import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.common.security.Roles;
import java.time.Clock;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties({AuthProperties.class, AuthProperties.Services.class})
public class AuthConfig {

    private static final Logger log = LoggerFactory.getLogger(AuthConfig.class);

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    JwtEncoder jwtEncoder(NetGuardianSecurityProperties props) {
        return new NimbusJwtEncoder(new com.nimbusds.jose.jwk.source.ImmutableSecret<>(NetGuardianSecurityAutoConfiguration.hmacKey(props.getJwtSecret())));
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @LoadBalanced
    RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }

    /**
     * Creates the first ADMIN from ADMIN_USERNAME / ADMIN_PASSWORD when no enabled admin exists.
     * Nothing is created when ADMIN_PASSWORD is empty or too weak — the credential never lives in SQL.
     */
    @Bean
    ApplicationRunner adminBootstrap(UserRepository users, RoleRepository roles, PasswordEncoder encoder, AuthProperties props,
                                     AuditService audit, TransactionTemplate tx) {
        return args -> tx.executeWithoutResult(status -> {
            if (users.anyEnabledAdmin()) return;
            var admin = props.admin();
            if (admin == null || admin.password() == null || admin.password().isBlank()) {
                log.warn("No ADMIN account exists and ADMIN_PASSWORD is not set — no administrator was created.");
                return;
            }
            String violation = PasswordPolicy.violation(admin.password(), admin.username());
            if (violation != null) {
                log.error("ADMIN_PASSWORD rejected ({}). No administrator was created.", violation);
                return;
            }
            if (users.existsByUsernameIgnoreCase(admin.username())) {
                log.warn("User '{}' exists but is not an enabled ADMIN; leaving it untouched.", admin.username());
                return;
            }
            User u = new User(admin.username(), admin.email(), "Platform Administrator", encoder.encode(admin.password()));
            u.setRoles(new HashSet<>(roles.findByNameIn(Set.of(Roles.ADMIN))));
            users.save(u);
            audit.recordAs(null, "system", "ADMIN_BOOTSTRAPPED", "User", u.getUsername(), Map.of());
            log.info("Initial administrator '{}' created.", u.getUsername());
        });
    }
}
