package com.netguardian.device.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.web.ApiException;
import com.netguardian.device.config.DeviceProperties;
import com.netguardian.device.domain.Entities.DeviceCredential;
import com.netguardian.device.domain.Entities.SecurityLevel;
import com.netguardian.device.domain.Entities.SnmpVersion;
import com.netguardian.device.domain.Repositories.CredentialRepository;
import com.netguardian.device.domain.Repositories.DeviceRepository;
import com.netguardian.device.web.Dtos.CredentialRequest;
import com.netguardian.device.web.Dtos.CredentialSecret;
import com.netguardian.device.web.Dtos.CredentialSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** SNMP credentials: write-only secrets, AES-256-GCM at rest, decrypted only for /internal consumers. */
@Service
public class CredentialService {

    private final CredentialRepository repo;
    private final DeviceRepository devices;
    private final CredentialCipher cipher;
    private final AuditService audit;
    private final short keyVersion;

    public CredentialService(CredentialRepository repo, DeviceRepository devices, CredentialCipher cipher, AuditService audit, DeviceProperties props) {
        this.repo = repo;
        this.devices = devices;
        this.cipher = cipher;
        this.audit = audit;
        this.keyVersion = props.credentials().keyVersion() <= 0 ? 1 : props.credentials().keyVersion();
    }

    @Transactional(readOnly = true)
    public List<CredentialSummary> list() {
        return repo.findAllByOrderByName().stream().map(c -> CredentialSummary.of(c, devices.countByCredentialId(c.getId()))).toList();
    }

    @Transactional
    public CredentialSummary create(CredentialRequest req) {
        if (repo.existsByNameIgnoreCase(req.name().trim())) throw ApiException.conflict("Credential name already used.", "name", "Already used");
        DeviceCredential c = new DeviceCredential(req.name().trim(), req.snmpVersion());
        apply(c, req, true);
        c = repo.save(c);
        audit.record("CREDENTIAL_CREATED", "DeviceCredential", c.getName(), Map.of("version", c.getSnmpVersion()));
        return CredentialSummary.of(c, 0);
    }

    @Transactional
    public CredentialSummary update(UUID id, CredentialRequest req) {
        DeviceCredential c = repo.findById(id).orElseThrow(() -> ApiException.notFound("Credential"));
        if (!c.getName().equalsIgnoreCase(req.name().trim()) && repo.existsByNameIgnoreCase(req.name().trim())) {
            throw ApiException.conflict("Credential name already used.", "name", "Already used");
        }
        c.setName(req.name().trim());
        boolean versionChanged = c.getSnmpVersion() != req.snmpVersion();
        c.setSnmpVersion(req.snmpVersion());
        apply(c, req, versionChanged);
        audit.record("CREDENTIAL_UPDATED", "DeviceCredential", c.getName());
        return CredentialSummary.of(c, devices.countByCredentialId(id));
    }

    @Transactional
    public void delete(UUID id, boolean force) {
        DeviceCredential c = repo.findById(id).orElseThrow(() -> ApiException.notFound("Credential"));
        long used = devices.countByCredentialId(id);
        if (used > 0 && !force) throw new ApiException(HttpStatus.CONFLICT, "Credential in use", "Used by " + used + " device(s). Reassign them first.");
        repo.delete(c); // FK is ON DELETE SET NULL: forced deletion leaves those devices on ICMP only
        audit.record("CREDENTIAL_DELETED", "DeviceCredential", c.getName(), Map.of("devicesDetached", used));
    }

    /** Internal only. Never logged; the record's toString hides the secrets. */
    @Transactional(readOnly = true)
    public CredentialSecret secret(UUID id) {
        DeviceCredential c = repo.findById(id).orElseThrow(() -> ApiException.notFound("Credential"));
        String aad = c.getId().toString();
        return new CredentialSecret(c.getId(), c.getSnmpVersion(), c.getPort(), cipher.decrypt(c.getCommunityEnc(), aad), c.getV3Username(),
                c.getSecurityLevel(), c.getAuthProtocol(), cipher.decrypt(c.getAuthKeyEnc(), aad), c.getPrivProtocol(), cipher.decrypt(c.getPrivKeyEnc(), aad));
    }

    /**
     * Validates and stores the request. {@code requireSecrets} = secrets must be present (creation or version change);
     * otherwise an omitted secret keeps the stored ciphertext.
     */
    void apply(DeviceCredential c, CredentialRequest req, boolean requireSecrets) {
        List<ApiException.FieldError> errors = new ArrayList<>();
        String aad = c.getId().toString();
        c.setPort(req.port() == null ? 161 : req.port());
        c.setKeyVersion(keyVersion);
        if (req.snmpVersion() == SnmpVersion.V2C) {
            if (has(req.community())) c.setCommunityEnc(cipher.encrypt(req.community(), aad));
            else if (requireSecrets || c.getCommunityEnc() == null) errors.add(new ApiException.FieldError("community", "Community is required for v2c"));
            c.setV3Username(null);
            c.setSecurityLevel(null);
            c.setAuthProtocol(null);
            c.setAuthKeyEnc(null);
            c.setPrivProtocol(null);
            c.setPrivKeyEnc(null);
        } else {
            if (!has(req.v3Username())) errors.add(new ApiException.FieldError("v3Username", "Username is required for v3"));
            SecurityLevel level = req.securityLevel() == null ? SecurityLevel.AUTH_PRIV : req.securityLevel();
            c.setV3Username(req.v3Username());
            c.setSecurityLevel(level);
            c.setCommunityEnc(null);
            if (level == SecurityLevel.NO_AUTH_NO_PRIV) {
                c.setAuthProtocol(null);
                c.setAuthKeyEnc(null);
            } else {
                if (!has(req.authProtocol())) errors.add(new ApiException.FieldError("authProtocol", "Required"));
                c.setAuthProtocol(req.authProtocol());
                secret(req.authKey(), "authKey", requireSecrets || c.getAuthKeyEnc() == null, errors).ifPresent(k -> c.setAuthKeyEnc(cipher.encrypt(k, aad)));
            }
            if (level == SecurityLevel.AUTH_PRIV) {
                if (!has(req.privProtocol())) errors.add(new ApiException.FieldError("privProtocol", "Required"));
                c.setPrivProtocol(req.privProtocol());
                secret(req.privKey(), "privKey", requireSecrets || c.getPrivKeyEnc() == null, errors).ifPresent(k -> c.setPrivKeyEnc(cipher.encrypt(k, aad)));
            } else {
                c.setPrivProtocol(null);
                c.setPrivKeyEnc(null);
            }
        }
        if (!errors.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", "Some fields are invalid.", errors);
    }

    /** SNMPv3 keys must be ≥ 8 characters (RFC 3414 password-to-key minimum). */
    private static java.util.Optional<String> secret(String value, String field, boolean required, List<ApiException.FieldError> errors) {
        if (!has(value)) {
            if (required) errors.add(new ApiException.FieldError(field, "At least 8 characters"));
            return java.util.Optional.empty();
        }
        if (value.length() < 8) {
            errors.add(new ApiException.FieldError(field, "At least 8 characters"));
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(value);
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }
}
