package com.netguardian.device.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.web.ApiException;
import com.netguardian.common.web.PageResponse;
import com.netguardian.device.client.Clients.CollectorClient;
import com.netguardian.device.client.Clients.SiblingClient;
import com.netguardian.device.domain.Entities.DeviceInterface;
import com.netguardian.device.domain.Entities.DeviceStatus;
import com.netguardian.device.domain.Entities.DeviceType;
import com.netguardian.device.domain.Entities.Environment;
import com.netguardian.device.domain.Entities.NetworkDevice;
import com.netguardian.device.domain.Repositories.CredentialRepository;
import com.netguardian.device.domain.Repositories.DeviceRepository;
import com.netguardian.device.domain.Repositories.InterfaceRepository;
import com.netguardian.device.domain.Repositories.LinkRepository;
import com.netguardian.device.domain.Repositories.SegmentRepository;
import com.netguardian.device.domain.Repositories.SiteRepository;
import com.netguardian.device.web.Dtos.ConnectivityTestResult;
import com.netguardian.device.web.Dtos.DeviceDetailDto;
import com.netguardian.device.web.Dtos.DeviceDto;
import com.netguardian.device.web.Dtos.DeviceRequest;
import com.netguardian.device.web.Dtos.InterfaceDto;
import com.netguardian.device.web.Dtos.MonitorableDevice;
import com.netguardian.device.web.Dtos.SnmpInventory;
import com.netguardian.device.web.Dtos.SnmpInterface;
import com.netguardian.device.web.Dtos.StatusUpdate;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeviceService {

    public record DeviceQuery(String q, DeviceType type, DeviceStatus status, UUID siteId, UUID segmentId, Environment environment,
                              int page, int size, String sort) { }

    private static final Set<String> SORTABLE = Set.of("name", "ipAddress", "type", "site", "status", "lastSuccessfulCheck", "createdAt", "manufacturer");

    private final DeviceRepository devices;
    private final InterfaceRepository interfaces;
    private final LinkRepository links;
    private final SiteRepository sites;
    private final SegmentRepository segments;
    private final CredentialRepository credentials;
    private final CollectorClient collector;
    private final SiblingClient siblings;
    private final AuditService audit;
    private final CredentialService credentialService;

    public DeviceService(DeviceRepository devices, InterfaceRepository interfaces, LinkRepository links, SiteRepository sites,
                         SegmentRepository segments, CredentialRepository credentials, CollectorClient collector, SiblingClient siblings,
                         AuditService audit, CredentialService credentialService) {
        this.devices = devices;
        this.interfaces = interfaces;
        this.links = links;
        this.sites = sites;
        this.segments = segments;
        this.credentials = credentials;
        this.collector = collector;
        this.siblings = siblings;
        this.audit = audit;
        this.credentialService = credentialService;
    }

    // ------------------------------------------------------------------ queries
    @Transactional(readOnly = true)
    public PageResponse<DeviceDto> list(DeviceQuery q) {
        String[] sortParts = (q.sort() == null || q.sort().isBlank() ? "name,asc" : q.sort()).split(",");
        String field = SORTABLE.contains(sortParts[0]) ? sortParts[0] : "name";
        boolean desc = sortParts.length > 1 && "desc".equalsIgnoreCase(sortParts[1]);
        int size = Math.min(Math.max(q.size(), 1), 200);

        Specification<NetworkDevice> spec = (root, cq, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (q.q() != null && !q.q().isBlank()) {
                String s = q.q().trim().toLowerCase(Locale.ROOT);
                // name contains, or IP prefix (host(inet) gives the dotted text form)
                p.add(cb.or(cb.like(cb.lower(root.get("name")), "%" + escape(s) + "%", '\\'),
                        cb.like(cb.function("host", String.class, root.get("ipAddress")), escape(s) + "%", '\\')));
            }
            if (q.type() != null) p.add(cb.equal(root.get("type"), q.type()));
            if (q.status() != null) {
                // a device with monitoring disabled is presented as UNKNOWN
                p.add(q.status() == DeviceStatus.UNKNOWN
                        ? cb.or(cb.equal(root.get("status"), DeviceStatus.UNKNOWN), cb.isFalse(root.get("monitoringEnabled")))
                        : cb.and(cb.equal(root.get("status"), q.status()), cb.isTrue(root.get("monitoringEnabled"))));
            }
            if (q.siteId() != null) p.add(cb.equal(root.get("site").get("id"), q.siteId()));
            if (q.segmentId() != null) p.add(cb.equal(root.get("segment").get("id"), q.segmentId()));
            if (q.environment() != null) p.add(cb.equal(root.get("environment"), q.environment()));

            if (cq.getResultType() != Long.class && cq.getResultType() != long.class) { // not the count query
                var nameOrder = cb.asc(cb.lower(root.get("name")));
                switch (field) {
                    case "status" -> {
                        // semantic order: DOWN → WARNING → UNKNOWN → UP (contract §Sort semantics)
                        var rank = cb.selectCase(root.get("status"))
                                .when(DeviceStatus.DOWN, 0).when(DeviceStatus.WARNING, 1).when(DeviceStatus.UNKNOWN, 2).otherwise(3);
                        cq.orderBy(desc ? cb.desc(rank) : cb.asc(rank), nameOrder);
                    }
                    case "site" -> {
                        var site = root.join("site", JoinType.LEFT);
                        cq.orderBy(desc ? cb.desc(site.get("name")) : cb.asc(site.get("name")), nameOrder);
                    }
                    case "name" -> cq.orderBy(desc ? cb.desc(cb.lower(root.get("name"))) : nameOrder);
                    default -> cq.orderBy(desc ? cb.desc(root.get(field)) : cb.asc(root.get(field)), nameOrder); // inet sorts numerically
                }
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        Page<NetworkDevice> page = devices.findAll(spec, PageRequest.of(Math.max(q.page(), 0), size, Sort.unsorted()));
        return PageResponse.of(page, DeviceDto::of);
    }

    @Transactional(readOnly = true)
    public DeviceDetailDto get(UUID id) {
        NetworkDevice d = find(id);
        return DeviceDetailDto.of(d, interfaces.countByDeviceId(id), siblings.openIncidentCount(id));
    }

    @Transactional(readOnly = true)
    public List<InterfaceDto> interfaces(UUID deviceId) {
        find(deviceId);
        return interfaces.findByDeviceIdOrderByIfIndex(deviceId).stream().map(InterfaceDto::of).toList();
    }

    /** All interfaces (or one device's), devices fetched eagerly for their names. */
    @Transactional(readOnly = true)
    public List<DeviceInterface> allInterfaces(UUID deviceId) {
        List<DeviceInterface> list = deviceId == null ? interfaces.findAll() : interfaces.findByDeviceIdOrderByIfIndex(deviceId);
        list.forEach(i -> i.getDevice().getName());
        return list;
    }

    // ------------------------------------------------------------------ commands
    @Transactional
    public DeviceDto create(DeviceRequest req) {
        checkUnique(req, new UUID(0, 0));
        NetworkDevice d = new NetworkDevice(req.name().trim(), req.ipAddress().trim(), req.type());
        apply(d, req);
        CurrentUser.get().ifPresent(u -> d.setCreatedBy(u.id()));
        NetworkDevice saved = devices.saveAndFlush(d); // merge() for assigned ids: use the managed copy
        audit.record("DEVICE_CREATED", "NetworkDevice", saved.getName(), Map.of("ip", saved.getIpAddress()));
        return DeviceDto.of(saved);
    }

    @Transactional
    public DeviceDto update(UUID id, DeviceRequest req) {
        NetworkDevice d = find(id);
        if (req.version() != null && req.version() != d.getVersion()) {
            throw ApiException.conflict("This device was modified by someone else. Reload and try again.");
        }
        checkUnique(req, id);
        d.setName(req.name().trim());
        d.setIpAddress(req.ipAddress().trim());
        d.setType(req.type());
        apply(d, req);
        devices.flush(); // surface version conflicts inside this request
        audit.record("DEVICE_UPDATED", "NetworkDevice", d.getName());
        return DeviceDto.of(d);
    }

    @Transactional
    public void delete(UUID id) {
        NetworkDevice d = find(id);
        links.deleteByDevice(id);
        devices.delete(d); // interfaces and discovered-host references cascade in SQL
        devices.flush();
        siblings.purgeMonitoring(id);
        audit.record("DEVICE_DELETED", "NetworkDevice", d.getName(), Map.of("ip", d.getIpAddress()));
    }

    @Transactional
    public InterfaceDto setInterfaceMonitored(UUID deviceId, UUID ifId, boolean monitored) {
        DeviceInterface i = interfaces.findById(ifId).filter(x -> x.getDevice().getId().equals(deviceId)).orElseThrow(() -> ApiException.notFound("Interface"));
        i.setMonitored(monitored);
        return InterfaceDto.of(i);
    }

    /** One-off probe through the collector; not stored as monitoring history. Read-write only for the audit row. */
    @Transactional
    public ConnectivityTestResult testConnectivity(UUID id) {
        NetworkDevice d = find(id);
        var r = collector.ping(d.getId(), d.getIpAddress());
        // Optional SNMP part: only when a credential is attached (snmpOk stays null otherwise = "not tested").
        Boolean snmpOk = null;
        String sysName = null;
        String error = r.error();
        if (d.getCredential() != null) {
            var s = collector.snmpSystem(d.getId(), d.getIpAddress(), credentialService.secret(d.getCredential().getId()).collectorPayload());
            snmpOk = s.ok();
            sysName = s.sysName();
            if (!s.ok() && s.error() != null) error = error == null ? "SNMP: " + s.error() : error + " — SNMP: " + s.error();
        }
        audit.record("CONNECTIVITY_TEST", "NetworkDevice", d.getName(), Map.of("reachable", r.reachable(), "snmp", String.valueOf(snmpOk)));
        return new ConnectivityTestResult(d.getId(), r.reachable(), r.packetsSent(), r.packetsReceived(), r.packetLossPct(),
                r.rttMinMs(), r.rttAvgMs(), r.rttMaxMs(), snmpOk, sysName, error, Instant.now(), r.source() == null ? "REAL" : r.source());
    }

    // ------------------------------------------------------------------ internal (monitoring pipeline)
    @Transactional(readOnly = true)
    public List<MonitorableDevice> monitorable() {
        return devices.findByMonitoringEnabledTrue().stream()
                .map(d -> new MonitorableDevice(d.getId(), d.getName(), d.getIpAddress(), d.getType(), d.getEnvironment(),
                        d.getCredential() == null ? null : d.getCredential().getId()))
                .toList();
    }

    @Transactional
    public void updateStatus(UUID id, StatusUpdate u) {
        NetworkDevice d = find(id);
        if (d.getStatus() != u.status()) d.setLastStatusChange(u.lastStatusChange() != null ? u.lastStatusChange() : Instant.now());
        d.setStatus(u.status());
        if (u.lastSuccessfulCheck() != null) d.setLastSuccessfulCheck(u.lastSuccessfulCheck());
    }

    /** Upserts the SNMP system group and interface table reported by a poll. Interfaces are matched by ifIndex. */
    @Transactional
    public List<InterfaceDto> applySnmpInventory(UUID id, SnmpInventory inv) {
        NetworkDevice d = find(id);
        if (inv.sysName() != null) d.setSysName(trim(inv.sysName(), 255));
        if (inv.sysDescr() != null) d.setSysDescr(inv.sysDescr());
        if (inv.sysObjectId() != null) d.setSysObjectId(trim(inv.sysObjectId(), 128));
        if (inv.uptimeSeconds() != null) d.setSysUptimeSeconds(inv.uptimeSeconds());
        List<InterfaceDto> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (SnmpInterface s : inv.interfaces() == null ? List.<SnmpInterface>of() : inv.interfaces()) {
            if (!seen.add(s.ifIndex())) continue;
            DeviceInterface i = interfaces.findByDeviceIdAndIfIndex(id, s.ifIndex()).orElseGet(() -> interfaces.save(new DeviceInterface(d, s.ifIndex(), s.name())));
            boolean changed = !String.valueOf(s.operStatus()).equals(i.getOperStatus()) || !String.valueOf(s.adminStatus()).equals(i.getAdminStatus());
            i.setName(trim(s.name(), 128));
            i.setDescription(trim(s.description(), 255));
            i.setAlias(trim(s.alias(), 255));
            i.setIfType(s.ifType());
            i.setSpeedBps(s.speedBps());
            if (s.macAddress() != null && s.macAddress().matches("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")) i.setMacAddress(s.macAddress());
            i.setMtu(s.mtu());
            if (s.adminStatus() != null) i.setAdminStatus(s.adminStatus());
            if (s.operStatus() != null) i.setOperStatus(s.operStatus());
            if (changed) i.setLastChange(Instant.now());
            out.add(InterfaceDto.of(i));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers
    NetworkDevice find(UUID id) {
        return devices.findById(id).orElseThrow(() -> ApiException.notFound("Device"));
    }

    private void checkUnique(DeviceRequest req, UUID selfId) {
        if (devices.nameTaken(req.name().trim(), selfId)) {
            throw ApiException.conflict("A device named \"" + req.name().trim() + "\" already exists.", "name", "Already used");
        }
        if (devices.ipTaken(req.ipAddress().trim(), selfId)) {
            throw ApiException.conflict("IP " + req.ipAddress().trim() + " is already assigned to another device.", "ipAddress", "Already used");
        }
    }

    private void apply(NetworkDevice d, DeviceRequest req) {
        d.setMacAddress(blankToNull(req.macAddress()));
        d.setManufacturer(blankToNull(req.manufacturer()));
        d.setModel(blankToNull(req.model()));
        d.setOperatingSystem(blankToNull(req.operatingSystem()));
        d.setDescription(blankToNull(req.description()));
        d.setEnvironment(req.environment());
        d.setMonitoringEnabled(req.monitoringEnabled());
        d.setSite(req.siteId() == null ? null : sites.findById(req.siteId()).orElseThrow(() -> ApiException.badRequest("Unknown site.", "siteId", "Unknown site")));
        var segment = req.segmentId() == null ? null : segments.findById(req.segmentId()).orElseThrow(() -> ApiException.badRequest("Unknown segment.", "segmentId", "Unknown segment"));
        if (segment != null && segment.getSite() != null && d.getSite() != null && !segment.getSite().getId().equals(d.getSite().getId())) {
            throw ApiException.badRequest("Segment belongs to another site.", "segmentId", "Not in the selected site");
        }
        d.setSegment(segment);
        d.setCredential(req.credentialId() == null ? null
                : credentials.findById(req.credentialId()).orElseThrow(() -> ApiException.badRequest("Unknown credential.", "credentialId", "Unknown credential")));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trim(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
