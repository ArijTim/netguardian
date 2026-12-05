package com.netguardian.auth.service;

import com.netguardian.auth.config.AuthProperties;
import com.netguardian.auth.domain.Repositories.RoleRepository;
import com.netguardian.auth.domain.Repositories.UserRepository;
import com.netguardian.auth.domain.User;
import com.netguardian.auth.web.Dtos.AuthResponse;
import com.netguardian.auth.web.Dtos.ChangePasswordRequest;
import com.netguardian.auth.web.Dtos.LoginRequest;
import com.netguardian.auth.web.Dtos.RegisterRequest;
import com.netguardian.auth.web.Dtos.UpdateMeRequest;
import com.netguardian.auth.web.Dtos.UserDto;
import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    /** Hash checked for unknown users so response time does not reveal which usernames exist. */
    private final String dummyHash;

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final TokenService tokens;
    private final AuditService audit;
    private final AuthProperties props;
    private final Clock clock;

    public AuthService(UserRepository users, RoleRepository roles, PasswordEncoder encoder, TokenService tokens,
                       AuditService audit, AuthProperties props, Clock clock) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.tokens = tokens;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
        this.dummyHash = encoder.encode(java.util.UUID.randomUUID().toString());
    }

    @Transactional(noRollbackFor = ApiException.class) // failed-login counters must be persisted
    public AuthResponse login(LoginRequest req) {
        Instant now = clock.instant();
        User user = users.findByUsernameIgnoreCase(req.username().trim()).orElse(null);
        if (user == null) {
            encoder.matches(req.password(), dummyHash);
            audit.recordAs(null, null, "USER_LOGIN_FAILED", "User", truncate(req.username()), Map.of("reason", "unknown user"));
            throw invalidCredentials();
        }
        if (user.isLocked(now)) {
            audit.recordAs(user.getId(), user.getUsername(), "USER_LOGIN_FAILED", "User", user.getUsername(), Map.of("reason", "locked"));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Account locked",
                    "Too many failed attempts. Try again after " + user.getLockedUntil() + ".");
        }
        if (!user.isEnabled() || !encoder.matches(req.password(), user.getPasswordHash())) {
            if (user.isEnabled()) user.registerFailedLogin(props.maxFailedLogins(), now.plus(Duration.ofMinutes(props.lockoutMinutes())));
            audit.recordAs(user.getId(), user.getUsername(), "USER_LOGIN_FAILED", "User", user.getUsername(),
                    Map.of("reason", user.isEnabled() ? "bad password" : "disabled"));
            throw invalidCredentials();
        }
        user.registerSuccessfulLogin(now);
        audit.recordAs(user.getId(), user.getUsername(), "USER_LOGIN", "User", user.getUsername(), Map.of());
        return respond(user);
    }

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        if (!props.registrationEnabled()) throw ApiException.forbidden("Self-registration is disabled. Ask an administrator.");
        PasswordPolicy.check(req.password(), req.username(), "password");
        if (users.existsByUsernameIgnoreCase(req.username())) throw ApiException.conflict("Username already taken.", "username", "Already taken");
        if (users.emailTakenByOther(req.email(), new java.util.UUID(0, 0))) throw ApiException.conflict("Email already registered.", "email", "Already registered");
        User user = new User(req.username().trim(), req.email().trim(), req.fullName().trim(), encoder.encode(req.password()));
        user.setRoles(new HashSet<>(roles.findByNameIn(Set.of(Roles.VIEWER)))); // self-registration never grants more
        user.registerSuccessfulLogin(clock.instant());
        user = users.save(user); // merge() for assigned ids: keep the managed instance
        audit.recordAs(user.getId(), user.getUsername(), "USER_REGISTERED", "User", user.getUsername(), Map.of());
        return respond(user);
    }

    @Transactional(readOnly = true)
    public UserDto me() {
        return UserDto.of(currentEntity());
    }

    @Transactional
    public UserDto updateMe(UpdateMeRequest req) {
        User user = currentEntity();
        if (users.emailTakenByOther(req.email(), user.getId())) throw ApiException.conflict("Email already used.", "email", "Already used");
        user.setEmail(req.email().trim());
        user.setFullName(req.fullName().trim());
        if (req.preferences() != null) {
            Map<String, Object> prefs = new HashMap<>(user.getPreferences());
            // only known, small preference keys are stored
            for (String key : Set.of("theme", "defaultRange")) {
                Object v = req.preferences().get(key);
                if (v instanceof String s && s.length() <= 20) prefs.put(key, s);
            }
            user.setPreferences(prefs);
        }
        return UserDto.of(user);
    }

    @Transactional
    public void changePassword(ChangePasswordRequest req) {
        User user = currentEntity();
        if (!encoder.matches(req.currentPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("Current password is incorrect.", "currentPassword", "Incorrect password");
        }
        PasswordPolicy.check(req.newPassword(), user.getUsername(), "newPassword");
        user.setPasswordHash(encoder.encode(req.newPassword()));
        audit.record("PASSWORD_CHANGED", "User", user.getUsername());
    }

    private User currentEntity() {
        var current = CurrentUser.require();
        User user = users.findById(current.id()).orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Unauthorized", "Account no longer exists."));
        if (!user.isEnabled()) throw new ApiException(HttpStatus.UNAUTHORIZED, "Unauthorized", "Account disabled.");
        return user;
    }

    private AuthResponse respond(User user) {
        var token = tokens.issue(user);
        return new AuthResponse(token.value(), "Bearer", token.expiresAt(), UserDto.of(user));
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "Invalid credentials", "Unknown user or wrong password.");
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 50 ? s.substring(0, 50) : s;
    }
}
