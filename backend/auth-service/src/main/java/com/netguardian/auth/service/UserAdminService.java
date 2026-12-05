package com.netguardian.auth.service;

import com.netguardian.auth.domain.Repositories.RoleRepository;
import com.netguardian.auth.domain.Repositories.UserRepository;
import com.netguardian.auth.domain.Role;
import com.netguardian.auth.domain.User;
import com.netguardian.auth.web.Dtos.UserDto;
import com.netguardian.auth.web.Dtos.UserRequest;
import com.netguardian.auth.web.Dtos.UserSummary;
import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserAdminService {

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final AuditService audit;

    public UserAdminService(UserRepository users, RoleRepository roles, PasswordEncoder encoder, AuditService audit) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<UserDto> list(String q) {
        return users.search(q == null ? "" : q.trim()).stream().map(UserDto::of).toList();
    }

    @Transactional(readOnly = true)
    public List<UserSummary> assignable() {
        return users.findEnabledWithAnyRole(Set.of(Roles.ADMIN, Roles.NETWORK_ADMIN, Roles.NETWORK_OPERATOR)).stream().map(UserSummary::of).toList();
    }

    @Transactional
    public UserDto create(UserRequest req) {
        if (req.username() == null || req.username().isBlank()) throw ApiException.badRequest("Username is required.", "username", "Required");
        if (users.existsByUsernameIgnoreCase(req.username())) throw ApiException.conflict("Username already taken.", "username", "Already taken");
        if (users.emailTakenByOther(req.email(), new UUID(0, 0))) throw ApiException.conflict("Email already used.", "email", "Already used");
        PasswordPolicy.check(req.password(), req.username(), "password");
        User u = new User(req.username().trim(), req.email().trim(), req.fullName().trim(), encoder.encode(req.password()));
        u.setEnabled(req.enabled() == null || req.enabled());
        u.setRoles(resolveRoles(req.roles()));
        u = users.save(u);
        audit.record("USER_CREATED", "User", u.getUsername(), Map.of("roles", u.roleNames()));
        return UserDto.of(u);
    }

    @Transactional
    public UserDto update(UUID id, UserRequest req) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        CurrentUser me = CurrentUser.require();
        boolean keepsAdmin = req.roles().contains(Roles.ADMIN);
        boolean enabled = req.enabled() == null || req.enabled();
        if (u.getId().equals(me.id()) && (!keepsAdmin || !enabled)) {
            throw ApiException.rule("Not allowed", "You cannot remove your own ADMIN role or disable yourself.");
        }
        if (users.emailTakenByOther(req.email(), id)) throw ApiException.conflict("Email already used.", "email", "Already used");
        Set<String> before = u.roleNames();
        u.setEmail(req.email().trim());
        u.setFullName(req.fullName().trim());
        u.setEnabled(enabled);
        u.setRoles(resolveRoles(req.roles()));
        if (req.password() != null && !req.password().isBlank()) {
            PasswordPolicy.check(req.password(), u.getUsername(), "password");
            u.setPasswordHash(encoder.encode(req.password()));
        }
        if (!users.anyEnabledAdmin()) throw ApiException.rule("Not allowed", "At least one enabled ADMIN account must remain.");
        audit.record(before.equals(u.roleNames()) ? "USER_UPDATED" : "ROLE_CHANGED", "User", u.getUsername(),
                Map.of("before", before, "after", u.roleNames(), "enabled", enabled));
        return UserDto.of(u);
    }

    @Transactional
    public void delete(UUID id) {
        if (id.equals(CurrentUser.require().id())) throw ApiException.rule("Not allowed", "You cannot delete your own account.");
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
        users.delete(u);
        users.flush();
        if (!users.anyEnabledAdmin()) throw ApiException.rule("Not allowed", "At least one enabled ADMIN account must remain.");
        audit.record("USER_DELETED", "User", u.getUsername());
    }

    private Set<Role> resolveRoles(Set<String> names) {
        List<Role> found = roles.findByNameIn(names);
        if (found.size() != names.size()) throw ApiException.badRequest("Unknown role.", "roles", "Unknown role");
        return new HashSet<>(found);
    }
}
