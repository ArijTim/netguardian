package com.netguardian.incident.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.common.web.ApiException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;

class RestUserDirectoryTest {

    @Test
    void noRegisteredAuthServiceIsReportedAsBadGatewayNotAsServerError() {
        // what the Eureka load balancer does before auth-service has registered
        RestClient.Builder lb = RestClient.builder().requestInterceptor((request, body, execution) -> {
            throw new IllegalStateException("No instances available for auth-service");
        });
        NetGuardianSecurityProperties security = new NetGuardianSecurityProperties();
        security.setInternalToken("t");
        var directory = new IncidentConfig.RestUserDirectory(lb, security, "http://auth-service");

        assertThatThrownBy(() -> directory.find(UUID.randomUUID()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }
}
