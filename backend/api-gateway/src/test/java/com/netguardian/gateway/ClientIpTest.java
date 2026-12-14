package com.netguardian.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ClientIpTest {

    private static final List<String> PROXY = List.of("172.28.0.10");

    @Test
    void ignoresForwardedForFromUntrustedPeer() {
        assertThat(GatewaySecurityConfig.clientIp("10.0.0.7", "1.2.3.4", PROXY)).isEqualTo("10.0.0.7");
        assertThat(GatewaySecurityConfig.clientIp("10.0.0.7", "1.2.3.4", List.of())).isEqualTo("10.0.0.7");
    }

    @Test
    void usesRightMostHopFromTrustedProxy() {
        // a client-forged first entry must not win: nginx appends the address it really saw
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", "6.6.6.6, 192.168.1.20", PROXY)).isEqualTo("192.168.1.20");
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", null, PROXY)).isEqualTo("172.28.0.10");
        assertThat(GatewaySecurityConfig.clientIp(null, "1.2.3.4", PROXY)).isEqualTo("unknown");
    }

    @Test
    void skipsTrustedProxiesWhenChained() {
        // browser → TLS proxy (172.28.0.11) → nginx (172.28.0.10) → gateway: nginx appends the TLS proxy's address
        List<String> chain = List.of("172.28.0.10", "172.28.0.11");
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", "192.168.1.20, 172.28.0.11", chain)).isEqualTo("192.168.1.20");
        // a forged entry left of the address the TLS proxy saw is ignored
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", "6.6.6.6, 192.168.1.20, 172.28.0.11", chain)).isEqualTo("192.168.1.20");
        // only trusted proxies in the chain: the left-most one is the best key available
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", "172.28.0.11", chain)).isEqualTo("172.28.0.11");
        // an empty hop stops the walk instead of letting the client skip further
        assertThat(GatewaySecurityConfig.clientIp("172.28.0.10", "6.6.6.6, , 172.28.0.11", chain)).isEqualTo("172.28.0.11");
    }
}
