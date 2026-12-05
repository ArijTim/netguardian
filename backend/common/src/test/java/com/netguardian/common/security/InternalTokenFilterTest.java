package com.netguardian.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class InternalTokenFilterTest {

    private final InternalTokenFilter filter = new InternalTokenFilter("s3cret-internal-token");

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void validTokenOnInternalPathGrantsInternalRole() throws Exception {
        var req = new MockHttpServletRequest("GET", "/internal/devices/monitorable");
        req.addHeader(InternalTokenFilter.HEADER, "s3cret-internal-token");
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_INTERNAL");
    }

    @Test
    void wrongTokenGrantsNothing() throws Exception {
        var req = new MockHttpServletRequest("GET", "/internal/devices/monitorable");
        req.addHeader(InternalTokenFilter.HEADER, "guess");
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void tokenIsIgnoredOutsideInternalPaths() throws Exception {
        var req = new MockHttpServletRequest("GET", "/devices");
        req.addHeader(InternalTokenFilter.HEADER, "s3cret-internal-token");
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void emptyConfiguredTokenNeverMatches() throws Exception {
        var open = new InternalTokenFilter("");
        var req = new MockHttpServletRequest("GET", "/internal/x");
        req.addHeader(InternalTokenFilter.HEADER, "");
        open.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
