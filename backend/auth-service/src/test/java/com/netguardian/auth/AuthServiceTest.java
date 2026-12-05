package com.netguardian.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.netguardian.auth.config.AuthProperties;
import com.netguardian.auth.domain.Repositories.RoleRepository;
import com.netguardian.auth.domain.Repositories.UserRepository;
import com.netguardian.auth.domain.User;
import com.netguardian.auth.service.AuthService;
import com.netguardian.auth.service.PasswordPolicy;
import com.netguardian.auth.service.TokenService;
import com.netguardian.auth.web.Dtos.LoginRequest;
import com.netguardian.auth.web.Dtos.RegisterRequest;
import com.netguardian.common.audit.AuditService;
import com.netguardian.common.web.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final TokenService tokens = mock(TokenService.class);
    private final AuditService audit = mock(AuditService.class);
    private final Instant now = Instant.parse("2026-12-01T10:00:00Z");
    private final AuthProperties props = new AuthProperties(480, true, 5, 15, null);
    private AuthService service;
    private User alice;

    @BeforeEach
    void setUp() {
        when(encoder.encode(anyString())).thenReturn("hash");
        service = new AuthService(users, roles, encoder, tokens, audit, props, Clock.fixed(now, ZoneOffset.UTC));
        alice = new User("alice", "alice@example.test", "Alice", "alice-hash");
        when(users.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(alice));
        when(tokens.issue(any())).thenReturn(new TokenService.IssuedToken("jwt", now.plusSeconds(3600)));
    }

    @Test
    void successfulLoginReturnsTokenAndResetsCounters() {
        when(encoder.matches("good-password-1", "alice-hash")).thenReturn(true);
        var res = service.login(new LoginRequest("alice", "good-password-1"));
        assertThat(res.accessToken()).isEqualTo("jwt");
        assertThat(alice.getLastLoginAt()).isEqualTo(now);
        assertThat(alice.getFailedLogins()).isZero();
    }

    @Test
    void fiveWrongPasswordsLockTheAccountForFifteenMinutes() {
        when(encoder.matches(anyString(), anyString())).thenReturn(false);
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.login(new LoginRequest("alice", "wrong")))
                    .isInstanceOf(ApiException.class).extracting("status").isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(alice.getLockedUntil()).isEqualTo(now.plusSeconds(15 * 60));
        // even the right password is refused while locked
        when(encoder.matches("good-password-1", "alice-hash")).thenReturn(true);
        assertThatThrownBy(() -> service.login(new LoginRequest("alice", "good-password-1")))
                .hasFieldOrPropertyWithValue("title", "Account locked");
    }

    @Test
    void unknownUserStillPaysThePasswordHashCost() {
        when(users.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.login(new LoginRequest("ghost", "whatever")))
                .hasFieldOrPropertyWithValue("title", "Invalid credentials");
        verify(encoder).matches(any(), anyString());
    }

    @Test
    void disabledAccountCannotLogInAndDoesNotAccumulateFailures() {
        alice.setEnabled(false);
        when(encoder.matches(anyString(), anyString())).thenReturn(true);
        assertThatThrownBy(() -> service.login(new LoginRequest("alice", "good-password-1"))).isInstanceOf(ApiException.class);
        assertThat(alice.getFailedLogins()).isZero();
    }

    @Test
    void registrationRejectsWeakPasswordsBeforeTouchingTheDatabase() {
        assertThatThrownBy(() -> service.register(new RegisterRequest("bob", "bob@example.test", "Bob", "short1")))
                .isInstanceOf(ApiException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        verify(users, never()).save(any());
    }

    @Test
    void registrationCanBeDisabled() {
        var closed = new AuthService(users, roles, encoder, tokens, audit, new AuthProperties(480, false, 5, 15, null), Clock.systemUTC());
        assertThatThrownBy(() -> closed.register(new RegisterRequest("bob", "bob@example.test", "Bob", "long-enough-pass-1")))
                .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void passwordPolicy() {
        assertThat(PasswordPolicy.violation("abcdefghijk1", "bob")).isNull();
        assertThat(PasswordPolicy.violation("abcdefghijkl", "bob")).isNotNull();   // no digit
        assertThat(PasswordPolicy.violation("123456789012", "bob")).isNotNull();   // no letter
        assertThat(PasswordPolicy.violation("abc1", "bob")).isNotNull();           // too short
        assertThat(PasswordPolicy.violation("operator2026", "OPERATOR2026")).isNotNull(); // equals username
    }
}
