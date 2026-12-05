package com.netguardian.device.web;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import com.netguardian.common.web.PageResponse;
import com.netguardian.device.domain.Entities.DeviceStatus;
import com.netguardian.device.domain.Entities.DeviceType;
import com.netguardian.device.domain.Entities.Environment;
import com.netguardian.device.domain.Entities.NetworkSegment;
import com.netguardian.device.domain.Entities.Site;
import com.netguardian.device.domain.Repositories.SegmentRepository;
import com.netguardian.device.domain.Repositories.SiteRepository;
import com.netguardian.device.service.Cidr;
import com.netguardian.device.service.CredentialService;
import com.netguardian.device.service.DeviceService;
import com.netguardian.device.service.DeviceService.DeviceQuery;
import com.netguardian.device.service.DiscoveryService;
import com.netguardian.device.service.TopologyService;
import com.netguardian.device.web.Dtos.AuthorizedNetworkDto;
import com.netguardian.device.web.Dtos.AuthorizedNetworkRequest;
import com.netguardian.device.web.Dtos.ConnectivityTestResult;
import com.netguardian.device.web.Dtos.CredentialRequest;
import com.netguardian.device.web.Dtos.CredentialSecret;
import com.netguardian.device.web.Dtos.CredentialSummary;
import com.netguardian.device.web.Dtos.DeviceDetailDto;
import com.netguardian.device.web.Dtos.DeviceDto;
import com.netguardian.device.web.Dtos.DeviceRequest;
import com.netguardian.device.web.Dtos.DiscoveryJobDto;
import com.netguardian.device.web.Dtos.DiscoveryRequest;
import com.netguardian.device.web.Dtos.ImportRequest;
import com.netguardian.device.web.Dtos.InterfaceDto;
import com.netguardian.device.web.Dtos.InterfacePatch;
import com.netguardian.device.web.Dtos.LinkRequest;
import com.netguardian.device.web.Dtos.MonitorableDevice;
import com.netguardian.device.web.Dtos.SegmentDto;
import com.netguardian.device.web.Dtos.SegmentRequest;
import com.netguardian.device.web.Dtos.SiteDto;
import com.netguardian.device.web.Dtos.SiteRequest;
import com.netguardian.device.web.Dtos.SnmpInventory;
import com.netguardian.device.web.Dtos.StatusUpdate;
import com.netguardian.device.web.Dtos.Topology;
import com.netguardian.device.web.Dtos.TopologyLink;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

public final class Controllers {

    private Controllers() {
    }

    @RestController
    @RequestMapping("/devices")
    public static class DeviceController {
        private final DeviceService service;

        public DeviceController(DeviceService service) {
            this.service = service;
        }

        @GetMapping
        @PreAuthorize(Roles.CAN_READ)
        public PageResponse<DeviceDto> list(@RequestParam(required = false) String q, @RequestParam(required = false) DeviceType type,
                                            @RequestParam(required = false) DeviceStatus status, @RequestParam(required = false) UUID siteId,
                                            @RequestParam(required = false) UUID segmentId, @RequestParam(required = false) Environment environment,
                                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String sort) {
            return service.list(new DeviceQuery(q, type, status, siteId, segmentId, environment, page, size, sort));
        }

        @GetMapping("/{id}")
        @PreAuthorize(Roles.CAN_READ)
        public DeviceDetailDto get(@PathVariable UUID id) {
            return service.get(id);
        }

        @PostMapping
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.CREATED)
        public DeviceDto create(@Valid @RequestBody DeviceRequest req) {
            return service.create(req);
        }

        @PutMapping("/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        public DeviceDto update(@PathVariable UUID id, @Valid @RequestBody DeviceRequest req) {
            return service.update(id, req);
        }

        @DeleteMapping("/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void delete(@PathVariable UUID id) {
            service.delete(id);
        }

        @PostMapping("/{id}/connectivity-test")
        @PreAuthorize(Roles.CAN_OPERATE)
        public ConnectivityTestResult test(@PathVariable UUID id) {
            return service.testConnectivity(id);
        }

        @GetMapping("/{id}/interfaces")
        @PreAuthorize(Roles.CAN_READ)
        public List<InterfaceDto> interfaces(@PathVariable UUID id) {
            return service.interfaces(id);
        }

        @PatchMapping("/{id}/interfaces/{ifId}")
        @PreAuthorize(Roles.CAN_MANAGE)
        public InterfaceDto patchInterface(@PathVariable UUID id, @PathVariable UUID ifId, @Valid @RequestBody InterfacePatch patch) {
            return service.setInterfaceMonitored(id, ifId, patch.monitored());
        }
    }

    /** Sites and segments: small reference data, managed directly through the repositories. */
    @RestController
    public static class LocationController {
        private final SiteRepository sites;
        private final SegmentRepository segments;
        private final AuditService audit;

        public LocationController(SiteRepository sites, SegmentRepository segments, AuditService audit) {
            this.sites = sites;
            this.segments = segments;
            this.audit = audit;
        }

        @GetMapping("/sites")
        @PreAuthorize(Roles.CAN_READ)
        @Transactional(readOnly = true)
        public List<SiteDto> sites() {
            return sites.findAllByOrderByName().stream().map(SiteDto::of).toList();
        }

        @PostMapping("/sites")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.CREATED)
        @Transactional
        public SiteDto createSite(@Valid @RequestBody SiteRequest req) {
            Site s = sites.saveAndFlush(new Site(req.name().trim(), req.address(), req.description()));
            audit.record("SITE_CREATED", "Site", s.getName());
            return SiteDto.of(s);
        }

        @PutMapping("/sites/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @Transactional
        public SiteDto updateSite(@PathVariable UUID id, @Valid @RequestBody SiteRequest req) {
            Site s = sites.findById(id).orElseThrow(() -> ApiException.notFound("Site"));
            s.setName(req.name().trim());
            s.setAddress(req.address());
            s.setDescription(req.description());
            return SiteDto.of(s);
        }

        @DeleteMapping("/sites/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Transactional
        public void deleteSite(@PathVariable UUID id) {
            Site s = sites.findById(id).orElseThrow(() -> ApiException.notFound("Site"));
            sites.delete(s); // devices and segments keep existing with site = NULL (FK ON DELETE SET NULL)
            audit.record("SITE_DELETED", "Site", s.getName());
        }

        @GetMapping("/segments")
        @PreAuthorize(Roles.CAN_READ)
        @Transactional(readOnly = true)
        public List<SegmentDto> segments() {
            return segments.findAllByOrderByName().stream().map(SegmentDto::of).toList();
        }

        @PostMapping("/segments")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.CREATED)
        @Transactional
        public SegmentDto createSegment(@Valid @RequestBody SegmentRequest req) {
            Cidr c = Cidr.parse(req.cidr());
            if (c == null) throw ApiException.badRequest("Invalid CIDR.", "cidr", "Format a.b.c.d/nn");
            Site site = req.siteId() == null ? null : sites.findById(req.siteId()).orElseThrow(() -> ApiException.badRequest("Unknown site.", "siteId", "Unknown"));
            NetworkSegment s = segments.saveAndFlush(new NetworkSegment(site, req.name().trim(), c.toString(), req.vlanId(), req.description()));
            audit.record("SEGMENT_CREATED", "NetworkSegment", s.getName());
            return SegmentDto.of(s);
        }

        @DeleteMapping("/segments/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Transactional
        public void deleteSegment(@PathVariable UUID id) {
            NetworkSegment s = segments.findById(id).orElseThrow(() -> ApiException.notFound("Segment"));
            segments.delete(s);
            audit.record("SEGMENT_DELETED", "NetworkSegment", s.getName());
        }
    }

    @RestController
    @RequestMapping("/credentials")
    @PreAuthorize(Roles.CAN_MANAGE)
    public static class CredentialController {
        private final CredentialService service;

        public CredentialController(CredentialService service) {
            this.service = service;
        }

        @GetMapping
        public List<CredentialSummary> list() {
            return service.list();
        }

        @PostMapping
        @ResponseStatus(HttpStatus.CREATED)
        public CredentialSummary create(@Valid @RequestBody CredentialRequest req) {
            return service.create(req);
        }

        @PutMapping("/{id}")
        public CredentialSummary update(@PathVariable UUID id, @Valid @RequestBody CredentialRequest req) {
            return service.update(id, req);
        }

        @DeleteMapping("/{id}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void delete(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean force) {
            service.delete(id, force);
        }
    }

    @RestController
    @RequestMapping("/topology")
    public static class TopologyController {
        private final TopologyService service;

        public TopologyController(TopologyService service) {
            this.service = service;
        }

        @GetMapping
        @PreAuthorize(Roles.CAN_READ)
        public Topology get() {
            return service.get();
        }

        @PostMapping("/links")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.CREATED)
        public TopologyLink create(@Valid @RequestBody LinkRequest req) {
            return service.create(req);
        }

        @DeleteMapping("/links/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void delete(@PathVariable UUID id) {
            service.delete(id);
        }
    }

    @RestController
    public static class DiscoveryController {
        private final DiscoveryService service;

        public DiscoveryController(DiscoveryService service) {
            this.service = service;
        }

        @GetMapping("/authorized-networks")
        @PreAuthorize(Roles.CAN_MANAGE)
        public List<AuthorizedNetworkDto> networks() {
            return service.authorizedNetworks();
        }

        @PostMapping("/authorized-networks")
        @PreAuthorize(Roles.IS_ADMIN)
        @ResponseStatus(HttpStatus.CREATED)
        public AuthorizedNetworkDto authorize(@Valid @RequestBody AuthorizedNetworkRequest req) {
            return service.authorize(req);
        }

        @DeleteMapping("/authorized-networks/{id}")
        @PreAuthorize(Roles.IS_ADMIN)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void revoke(@PathVariable UUID id) {
            service.revoke(id);
        }

        @GetMapping("/discovery/jobs")
        @PreAuthorize(Roles.CAN_MANAGE)
        public List<DiscoveryJobDto> jobs() {
            return service.recent();
        }

        @GetMapping("/discovery/jobs/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        public DiscoveryJobDto job(@PathVariable UUID id) {
            return service.job(id);
        }

        @PostMapping("/discovery/jobs")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.ACCEPTED)
        public DiscoveryJobDto start(@Valid @RequestBody DiscoveryRequest req) {
            DiscoveryJobDto created = service.create(req); // committed before the collector is contacted
            return service.dispatch(created.id());
        }

        @PostMapping("/discovery/jobs/{id}/cancel")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void cancel(@PathVariable UUID id) {
            service.cancel(id);
        }

        @PostMapping("/discovery/jobs/{id}/import")
        @PreAuthorize(Roles.CAN_MANAGE)
        public List<DeviceDto> importHosts(@PathVariable UUID id, @Valid @RequestBody ImportRequest req) {
            return service.importHosts(id, req.hosts());
        }
    }

    /** Service-to-service endpoints (X-Internal-Token; never routed by the gateway). */
    @RestController
    @RequestMapping("/internal")
    public static class InternalController {
        private final DeviceService devices;
        private final CredentialService credentials;

        public InternalController(DeviceService devices, CredentialService credentials) {
            this.devices = devices;
            this.credentials = credentials;
        }

        @GetMapping("/devices/monitorable")
        public List<MonitorableDevice> monitorable() {
            return devices.monitorable();
        }

        @GetMapping("/credentials/{id}/secret")
        public CredentialSecret secret(@PathVariable UUID id) {
            return credentials.secret(id);
        }

        @PatchMapping("/devices/{id}/status")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void status(@PathVariable UUID id, @Valid @RequestBody StatusUpdate update) {
            devices.updateStatus(id, update);
        }

        @PutMapping("/devices/{id}/snmp-inventory")
        public List<InterfaceDto> snmpInventory(@PathVariable UUID id, @Valid @RequestBody SnmpInventory inventory) {
            return devices.applySnmpInventory(id, inventory);
        }

        @GetMapping("/devices/{id}/interfaces")
        public List<InterfaceDto> interfaces(@PathVariable UUID id) {
            return devices.interfaces(id);
        }

        public record InterfaceWithDevice(UUID id, UUID deviceId, String deviceName, int ifIndex, String name, String description, String alias,
                                          Long speedBps, String macAddress, String adminStatus, String operStatus, boolean monitored, java.time.Instant lastChange) { }

        @GetMapping("/interfaces")
        @org.springframework.transaction.annotation.Transactional(readOnly = true)
        public List<InterfaceWithDevice> allInterfaces(@RequestParam(required = false) UUID deviceId) {
            return devices.allInterfaces(deviceId).stream().map(i -> new InterfaceWithDevice(i.getId(), i.getDevice().getId(), i.getDevice().getName(),
                    i.getIfIndex(), i.getName(), i.getDescription(), i.getAlias(), i.getSpeedBps(), i.getMacAddress(), i.getAdminStatus(),
                    i.getOperStatus(), i.isMonitored(), i.getLastChange())).toList();
        }

        @GetMapping("/devices")
        public List<DeviceDto> all() {
            return devices.list(new DeviceQuery(null, null, null, null, null, null, 0, 200, "name,asc")).content();
        }
    }
}
