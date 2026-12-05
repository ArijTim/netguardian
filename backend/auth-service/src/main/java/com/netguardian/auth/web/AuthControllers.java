package com.netguardian.auth.web;

import com.netguardian.auth.config.AuthProperties;
import com.netguardian.auth.service.AuthService;
import com.netguardian.auth.service.UserAdminService;
import com.netguardian.auth.web.Dtos.AuditEventDto;
import com.netguardian.auth.web.Dtos.AuthResponse;
import com.netguardian.auth.web.Dtos.ChangePasswordRequest;
import com.netguardian.auth.web.Dtos.LoginRequest;
import com.netguardian.auth.web.Dtos.RegisterRequest;
import com.netguardian.auth.web.Dtos.UpdateMeRequest;
import com.netguardian.auth.web.Dtos.UserDto;
import com.netguardian.auth.web.Dtos.UserRequest;
import com.netguardian.auth.web.Dtos.UserSummary;
import com.netguardian.common.audit.AuditService;
import com.netguardian.common.client.InternalClients;
import com.netguardian.common.security.NetGuardianSecurityProperties;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.PageResponse;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

public final class AuthControllers {

    private AuthControllers() {
    }

    @RestController
    @RequestMapping("/auth")
    public static class AuthController {
        private final AuthService auth;

        public AuthController(AuthService auth) {
            this.auth = auth;
        }

        @PostMapping("/login")
        public AuthResponse login(@Valid @RequestBody LoginRequest req) {
            return auth.login(req);
        }

        @PostMapping("/register")
        @ResponseStatus(HttpStatus.CREATED)
        public AuthResponse register(@Valid @RequestBody RegisterRequest req) {
            return auth.register(req);
        }

        @GetMapping("/me")
        public UserDto me() {
            return auth.me();
        }

        @PutMapping("/me")
        public UserDto updateMe(@Valid @RequestBody UpdateMeRequest req) {
            return auth.updateMe(req);
        }

        @PutMapping("/me/password")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void changePassword(@Valid @RequestBody ChangePasswordRequest req) {
            auth.changePassword(req);
        }
    }

    @RestController
    @RequestMapping("/users")
    public static class UserController {
        private final UserAdminService service;

        public UserController(UserAdminService service) {
            this.service = service;
        }

        @GetMapping
        @PreAuthorize(Roles.IS_ADMIN)
        public PageResponse<UserDto> list(@RequestParam(required = false) String q) {
            List<UserDto> all = service.list(q);
            return PageResponse.ofList(all, 0, Math.max(1, all.size()));
        }

        @PostMapping
        @PreAuthorize(Roles.IS_ADMIN)
        @ResponseStatus(HttpStatus.CREATED)
        public UserDto create(@Valid @RequestBody UserRequest req) {
            return service.create(req);
        }

        @PutMapping("/{id}")
        @PreAuthorize(Roles.IS_ADMIN)
        public UserDto update(@PathVariable UUID id, @Valid @RequestBody UserRequest req) {
            return service.update(id, req);
        }

        @DeleteMapping("/{id}")
        @PreAuthorize(Roles.IS_ADMIN)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void delete(@PathVariable UUID id) {
            service.delete(id);
        }

        @GetMapping("/assignable")
        @PreAuthorize(Roles.CAN_OPERATE)
        public List<UserSummary> assignable() {
            return service.assignable();
        }
    }

    /** Directory lookup for incident assignment (internal network only). */
    @RestController
    @RequestMapping("/internal/users")
    public static class InternalUserController {
        private final com.netguardian.auth.domain.Repositories.UserRepository users;

        public InternalUserController(com.netguardian.auth.domain.Repositories.UserRepository users) {
            this.users = users;
        }

        public record DirectoryEntry(UUID id, String username, String fullName, boolean enabled, List<String> roles) { }

        @GetMapping("/{id}")
        @org.springframework.transaction.annotation.Transactional(readOnly = true)
        public DirectoryEntry get(@PathVariable UUID id) {
            var u = users.findById(id).orElseThrow(() -> com.netguardian.common.web.ApiException.notFound("User"));
            return new DirectoryEntry(u.getId(), u.getUsername(), u.getFullName(), u.isEnabled(), List.copyOf(u.roleNames()));
        }
    }

    /** Merges the audit trail of auth-service with the other services' /internal/audit endpoints. */
    @RestController
    @RequestMapping("/audit")
    public static class AuditController {
        private static final Logger log = LoggerFactory.getLogger(AuditController.class);
        private final AuditService audit;
        private final RestClient.Builder lbBuilder;
        private final NetGuardianSecurityProperties security;
        private final AuthProperties.Services services;

        public AuditController(AuditService audit, RestClient.Builder lbBuilder, NetGuardianSecurityProperties security, AuthProperties.Services services) {
            this.audit = audit;
            this.lbBuilder = lbBuilder;
            this.security = security;
            this.services = services;
        }

        @GetMapping
        @PreAuthorize(Roles.IS_ADMIN)
        public PageResponse<AuditEventDto> list(
                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
            Instant t = to == null ? Instant.now() : to;
            Instant f = from == null ? t.minus(Duration.ofDays(30)) : from;
            List<AuditEventDto> all = new ArrayList<>(audit.latest(f, t, 200).stream().map(e -> toDto("auth", e)).toList());
            for (String source : services.auditSources()) {
                String[] parts = source.split(":");
                String serviceId = parts[0];
                String label = parts.length > 1 ? parts[1] : serviceId;
                try {
                    RestClient client = InternalClients.create(lbBuilder, "http://" + serviceId, security.getInternalToken(), Duration.ofSeconds(3));
                    List<AuditService.AuditEntry> entries = client.get()
                            .uri(u -> u.path("/internal/audit").queryParam("from", f).queryParam("to", t).build())
                            .retrieve().body(new ParameterizedTypeReference<>() { });
                    if (entries != null) entries.forEach(e -> all.add(toDto(label, e)));
                } catch (RuntimeException e) {
                    log.warn("Audit source {} unavailable: {}", serviceId, e.getMessage());
                }
            }
            all.sort(Comparator.comparing(AuditEventDto::occurredAt).reversed());
            return PageResponse.ofList(all, 0, 200);
        }

        private static AuditEventDto toDto(String service, AuditService.AuditEntry e) {
            return new AuditEventDto(e.id(), service, e.occurredAt(), e.actorUsername(), e.action(), e.resourceType(), e.resourceId(), e.clientIp(), e.details());
        }
    }
}
