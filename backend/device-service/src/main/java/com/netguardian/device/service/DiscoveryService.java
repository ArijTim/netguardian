package com.netguardian.device.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.web.ApiException;
import com.netguardian.device.client.Clients.CollectorClient;
import com.netguardian.device.client.Clients.DiscoveryHost;
import com.netguardian.device.client.Clients.DiscoveryStart;
import com.netguardian.device.config.DeviceProperties;
import com.netguardian.device.domain.Entities.AuthorizedNetwork;
import com.netguardian.device.domain.Entities.DeviceType;
import com.netguardian.device.domain.Entities.DiscoveredHost;
import com.netguardian.device.domain.Entities.DiscoveryJob;
import com.netguardian.device.domain.Entities.DiscoveryStatus;
import com.netguardian.device.domain.Entities.Environment;
import com.netguardian.device.domain.Entities.HostStatus;
import com.netguardian.device.domain.Repositories.AuthorizedNetworkRepository;
import com.netguardian.device.domain.Repositories.CredentialRepository;
import com.netguardian.device.domain.Repositories.DeviceRepository;
import com.netguardian.device.domain.Repositories.DiscoveredHostRepository;
import com.netguardian.device.domain.Repositories.DiscoveryJobRepository;
import com.netguardian.device.web.Dtos.AuthorizedNetworkDto;
import com.netguardian.device.web.Dtos.AuthorizedNetworkRequest;
import com.netguardian.device.web.Dtos.DeviceDto;
import com.netguardian.device.web.Dtos.DeviceRequest;
import com.netguardian.device.web.Dtos.DiscoveredHostDto;
import com.netguardian.device.web.Dtos.DiscoveryJobDto;
import com.netguardian.device.web.Dtos.DiscoveryRequest;
import com.netguardian.device.web.Dtos.ImportHostRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authorized discovery. Server-side guards (the UI checks are convenience only):
 * the range must be inside an ADMIN-approved network, private (RFC 1918) unless explicitly allowed,
 * at most /22 per job, rate ≤ DISCOVERY_MAX_RATE_PPS, one running job at a time.
 */
@Service
public class DiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(DiscoveryService.class);
    public static final int MIN_JOB_PREFIX = 22;
    public static final int MIN_AUTHORIZED_PREFIX = 16;

    private final AuthorizedNetworkRepository networks;
    private final DiscoveryJobRepository jobs;
    private final DiscoveredHostRepository hosts;
    private final CredentialRepository credentials;
    private final DeviceRepository devices;
    private final CredentialService credentialService;
    private final DeviceService deviceService;
    private final CollectorClient collector;
    private final AuditService audit;
    private final DeviceProperties.Discovery rules;

    public DiscoveryService(AuthorizedNetworkRepository networks, DiscoveryJobRepository jobs, DiscoveredHostRepository hosts,
                            CredentialRepository credentials, DeviceRepository devices, CredentialService credentialService,
                            DeviceService deviceService, CollectorClient collector, AuditService audit, DeviceProperties props) {
        this.networks = networks;
        this.jobs = jobs;
        this.hosts = hosts;
        this.credentials = credentials;
        this.devices = devices;
        this.credentialService = credentialService;
        this.deviceService = deviceService;
        this.collector = collector;
        this.audit = audit;
        this.rules = props.discovery();
    }

    // ------------------------------------------------------------------ guards (pure, unit-tested)
    /** @return the normalized range, or throws a 400/422 explaining why it is refused. */
    public static Cidr validateAuthorizedRange(String raw, boolean allowNonPrivate) {
        Cidr c = Cidr.parse(raw);
        if (c == null) throw ApiException.badRequest("Invalid CIDR.", "cidr", "Format a.b.c.d/nn");
        if (c.prefix() < MIN_AUTHORIZED_PREFIX) throw ApiException.rule("Range too large", "Authorized ranges are limited to /16 or smaller.", "cidr", "Max /16");
        if (!allowNonPrivate && !c.isPrivate()) {
            throw ApiException.rule("Public range refused", "Only RFC 1918 private ranges can be authorized (DISCOVERY_ALLOW_NON_PRIVATE=false).", "cidr", "Private ranges only");
        }
        return c;
    }

    public static Cidr validateJobRange(String raw, boolean allowNonPrivate) {
        Cidr c = Cidr.parse(raw);
        if (c == null) throw ApiException.badRequest("Invalid CIDR.", "cidr", "Format a.b.c.d/nn");
        if (c.prefix() < MIN_JOB_PREFIX) throw ApiException.rule("Range too large", "A discovery job covers at most a /22 (1,024 addresses).", "cidr", "Max /22");
        if (!allowNonPrivate && !c.isPrivate()) throw ApiException.rule("Public range refused", "Discovery is limited to private ranges.", "cidr", "Private ranges only");
        return c;
    }

    // ------------------------------------------------------------------ authorized networks
    @Transactional(readOnly = true)
    public List<AuthorizedNetworkDto> authorizedNetworks() {
        return networks.findAllByOrderByCidr().stream().map(AuthorizedNetworkDto::of).toList();
    }

    @Transactional
    public AuthorizedNetworkDto authorize(AuthorizedNetworkRequest req) {
        Cidr c = validateAuthorizedRange(req.cidr(), rules.allowNonPrivate());
        if (networks.existsCidr(c.toString())) throw ApiException.conflict("Range already authorized.", "cidr", "Already authorized");
        AuthorizedNetwork n = networks.save(new AuthorizedNetwork(c.toString(), req.description().trim(), CurrentUser.require().id()));
        audit.record("AUTHORIZED_NETWORK_ADDED", "AuthorizedNetwork", c.toString());
        return AuthorizedNetworkDto.of(n);
    }

    @Transactional
    public void revoke(UUID id) {
        AuthorizedNetwork n = networks.findById(id).orElseThrow(() -> ApiException.notFound("Authorized network"));
        try {
            networks.delete(n);
            networks.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw ApiException.conflict("Discovery jobs reference this range; it cannot be revoked while they exist.");
        }
        audit.record("AUTHORIZED_NETWORK_REMOVED", "AuthorizedNetwork", n.getCidr());
    }

    // ------------------------------------------------------------------ jobs
    @Transactional
    public DiscoveryJobDto create(DiscoveryRequest req) {
        Cidr c = validateJobRange(req.cidr(), rules.allowNonPrivate());
        AuthorizedNetwork net = networks.findContaining(c.toString()).orElseThrow(() ->
                ApiException.rule("Range not authorized", c + " is not inside an administrator-approved network.", "cidr", "Not inside an authorized network"));
        if (jobs.existsByStatusIn(List.of(DiscoveryStatus.QUEUED, DiscoveryStatus.RUNNING))) {
            throw ApiException.conflict("Only one discovery job can run at a time.");
        }
        DiscoveryJob job = new DiscoveryJob(net, c.toString(), CurrentUser.require().id());
        job.setUseSnmp(req.useSnmp());
        if (req.useSnmp() && req.credentialId() != null) {
            job.setCredential(credentials.findById(req.credentialId()).orElseThrow(() -> ApiException.badRequest("Unknown credential.", "credentialId", "Unknown")));
        }
        job.setTimeoutMs(req.timeoutMs() == null ? 1000 : req.timeoutMs());
        job.setRateLimitPps(Math.min(req.rateLimitPps() == null ? 20 : req.rateLimitPps(), Math.max(1, rules.maxRatePps())));
        job.setTotalHosts((int) c.hostCount());
        job = jobs.saveAndFlush(job);
        audit.record("DISCOVERY_STARTED", "DiscoveryJob", job.getCidr(), Map.of("snmp", req.useSnmp(), "pps", job.getRateLimitPps()));
        return DiscoveryJobDto.of(job, List.of());
    }

    /** Hands the job to the Python collector (called right after {@link #create} commits). */
    @Transactional
    public DiscoveryJobDto dispatch(UUID jobId) {
        DiscoveryJob job = jobs.findById(jobId).orElseThrow(() -> ApiException.notFound("Discovery job"));
        Map<String, Object> snmp = null;
        if (job.isUseSnmp() && job.getCredential() != null) {
            snmp = credentialService.secret(job.getCredential().getId()).collectorPayload();
        }
        try {
            collector.startDiscovery(new DiscoveryStart(job.getId(), job.getCidr(), job.getTimeoutMs(), job.getRateLimitPps(), snmp));
            job.setStatus(DiscoveryStatus.RUNNING);
            job.setStartedAt(Instant.now());
        } catch (ApiException e) {
            job.setStatus(DiscoveryStatus.FAILED);
            job.setErrorMessage("Collector unavailable — the job could not be started.");
            job.setFinishedAt(Instant.now());
        }
        return DiscoveryJobDto.of(job, List.of());
    }

    @Transactional(readOnly = true)
    public List<DiscoveryJobDto> recent() {
        return jobs.findTop20ByOrderByCreatedAtDesc().stream().map(j -> DiscoveryJobDto.of(j, null)).toList();
    }

    /** Returns the job, first pulling progress from the collector while it is running. */
    @Transactional
    public DiscoveryJobDto job(UUID id) {
        DiscoveryJob job = jobs.findById(id).orElseThrow(() -> ApiException.notFound("Discovery job"));
        if (job.getStatus() == DiscoveryStatus.RUNNING) refresh(job);
        return DiscoveryJobDto.of(job, hosts.findByJobOrdered(id).stream().map(DiscoveredHostDto::of).toList());
    }

    private void refresh(DiscoveryJob job) {
        try {
            var st = collector.discoveryStatus(job.getId());
            if (st == null) return;
            job.setScannedHosts(Math.min(st.scannedHosts(), job.getTotalHosts()));
            Cidr range = Cidr.parse(job.getCidr());
            for (DiscoveryHost h : st.hosts() == null ? List.<DiscoveryHost>of() : st.hosts()) {
                Long ip = Cidr.parseIpv4(h.ip());
                if (ip == null || range == null || !range.contains(new Cidr(ip, 32))) continue; // never trust out-of-scope results
                if (hosts.findByJobAndIp(job.getId(), h.ip()).isPresent()) continue;
                DiscoveredHost dh = new DiscoveredHost(job, h.ip());
                if (h.mac() != null && h.mac().matches("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")) dh.setMacAddress(h.mac());
                dh.setHostname(cut(h.hostname(), 255));
                dh.setRttMs(h.rttMs() == null ? null : BigDecimal.valueOf(h.rttMs()).setScale(3, java.math.RoundingMode.HALF_UP));
                dh.setSysName(cut(h.sysName(), 255));
                dh.setSysDescr(h.sysDescr());
                dh.setSysObjectId(cut(h.sysObjectId(), 128));
                dh.setVendor(cut(h.vendor(), 100));
                dh.setSuggestedType(parseType(h.suggestedType()));
                dh.setTypeConfidence(h.typeConfidence() != null && Set.of("HIGH", "MEDIUM", "LOW").contains(h.typeConfidence()) ? h.typeConfidence() : null);
                dh.setStatus(devices.findByIp(h.ip()).isPresent() ? HostStatus.ALREADY_KNOWN : HostStatus.NEW);
                hosts.save(dh);
            }
            job.setFoundHosts(hosts.findByJobOrdered(job.getId()).size());
            switch (String.valueOf(st.status())) {
                case "COMPLETED" -> { job.setStatus(DiscoveryStatus.COMPLETED); job.setFinishedAt(Instant.now()); }
                case "FAILED" -> { job.setStatus(DiscoveryStatus.FAILED); job.setErrorMessage(cut(st.error(), 500)); job.setFinishedAt(Instant.now()); }
                default -> { }
            }
        } catch (ApiException e) {
            log.warn("Discovery job {} progress unavailable: {}", job.getId(), e.getMessage());
        }
    }

    @Transactional
    public void cancel(UUID id) {
        DiscoveryJob job = jobs.findById(id).orElseThrow(() -> ApiException.notFound("Discovery job"));
        if (job.getStatus() == DiscoveryStatus.QUEUED || job.getStatus() == DiscoveryStatus.RUNNING) {
            job.setStatus(DiscoveryStatus.CANCELLED);
            job.setFinishedAt(Instant.now());
            audit.record("DISCOVERY_CANCELLED", "DiscoveryJob", job.getCidr());
        }
    }

    @Transactional
    public List<DeviceDto> importHosts(UUID jobId, List<ImportHostRequest> reqs) {
        DiscoveryJob job = jobs.findById(jobId).orElseThrow(() -> ApiException.notFound("Discovery job"));
        List<DeviceDto> created = new ArrayList<>();
        for (ImportHostRequest r : reqs) {
            DiscoveredHost h = hosts.findById(r.hostId()).filter(x -> x.getJob().getId().equals(job.getId()))
                    .orElseThrow(() -> ApiException.badRequest("Host is not part of this job.", "hosts", "Unknown host"));
            if (h.getStatus() != HostStatus.NEW) continue;
            DeviceDto d = deviceService.create(new DeviceRequest(r.name(), h.getIpAddress(), h.getMacAddress(), r.type(), h.getVendor(), null,
                    cut(h.getSysDescr(), 150), r.siteId(), null, "Imported from discovery " + job.getCidr(), r.credentialId(),
                    Environment.PRODUCTION, true, null));
            h.setStatus(HostStatus.IMPORTED);
            h.setImportedDevice(devices.getReferenceById(d.id()));
            created.add(d);
        }
        audit.record("DISCOVERY_IMPORTED", "DiscoveryJob", job.getCidr(), Map.of("devices", created.size()));
        return created;
    }

    private static DeviceType parseType(String s) {
        if (s == null) return null;
        try { return DeviceType.valueOf(s); } catch (IllegalArgumentException e) { return null; }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
