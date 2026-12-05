package com.netguardian.device.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.netguardian.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class DiscoveryGuardsTest {

    @Test
    void cidrParsingNormalizesHostBits() {
        assertThat(Cidr.parse("192.168.77.13/24")).hasToString("192.168.77.0/24");
        assertThat(Cidr.parse("10.0.0.0/33")).isNull();
        assertThat(Cidr.parse("300.1.1.1/24")).isNull();
        assertThat(Cidr.parse("nonsense")).isNull();
    }

    @Test
    void hostCountExcludesNetworkAndBroadcast() {
        assertThat(Cidr.parse("192.168.77.0/24").hostCount()).isEqualTo(254);
        assertThat(Cidr.parse("10.0.0.0/31").hostCount()).isEqualTo(2);
        assertThat(Cidr.parse("10.0.0.5/32").hostCount()).isEqualTo(1);
    }

    @Test
    void containment() {
        assertThat(Cidr.parse("10.0.0.0/16").contains(Cidr.parse("10.0.10.0/24"))).isTrue();
        assertThat(Cidr.parse("10.0.10.0/24").contains(Cidr.parse("10.0.0.0/16"))).isFalse();
        assertThat(Cidr.parse("10.0.10.0/24").contains(Cidr.parse("10.0.11.0/24"))).isFalse();
    }

    @Test
    void privateRanges() {
        assertThat(Cidr.parse("172.20.0.0/16").isPrivate()).isTrue();
        assertThat(Cidr.parse("172.32.0.0/16").isPrivate()).isFalse();
        assertThat(Cidr.parse("8.8.8.0/24").isPrivate()).isFalse();
        assertThat(Cidr.parse("192.168.0.0/15").isPrivate()).isFalse(); // straddles outside 192.168/16
    }

    @Test
    void publicRangesAreRefusedUnlessExplicitlyAllowed() {
        assertThatThrownBy(() -> DiscoveryService.validateJobRange("8.8.8.0/24", false))
                .isInstanceOf(ApiException.class).extracting("status").isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(DiscoveryService.validateJobRange("8.8.8.0/24", true)).hasToString("8.8.8.0/24");
    }

    @Test
    void jobSizeIsCappedAtSlash22() {
        assertThat(DiscoveryService.validateJobRange("10.1.0.0/22", false).hostCount()).isEqualTo(1022);
        assertThatThrownBy(() -> DiscoveryService.validateJobRange("10.1.0.0/21", false)).hasMessageContaining("/22");
    }

    @Test
    void authorizedRangesAreCappedAtSlash16() {
        assertThatThrownBy(() -> DiscoveryService.validateAuthorizedRange("10.0.0.0/8", false)).hasMessageContaining("/16");
        assertThat(DiscoveryService.validateAuthorizedRange("10.0.0.0/16", false)).hasToString("10.0.0.0/16");
    }

    @Test
    void malformedRangeIsABadRequest() {
        assertThatThrownBy(() -> DiscoveryService.validateJobRange("10.0.0/24", false))
                .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
