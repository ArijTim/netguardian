package com.netguardian.device.config;

import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.device.service.CredentialCipher;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@Configuration
@EnableAsync
@EnableScheduling
@EnableConfigurationProperties(DeviceProperties.class)
public class DeviceConfig {

    @Bean
    CredentialCipher credentialCipher(DeviceProperties props) {
        return new CredentialCipher(props.credentials().encryptionKey());
    }

    @Bean("internalToken")
    String internalToken(NetGuardianSecurityProperties security) {
        return security.getInternalToken();
    }

    /** Plain builder for static URLs (Python collector). */
    @Bean
    @Primary
    RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }

    /** Eureka-resolved builder for sibling services (http://monitoring-service, ...). */
    @Bean("loadBalanced")
    @LoadBalanced
    RestClient.Builder loadBalancedRestClientBuilder() {
        return RestClient.builder();
    }
}
