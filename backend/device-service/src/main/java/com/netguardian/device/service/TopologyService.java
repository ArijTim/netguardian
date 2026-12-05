package com.netguardian.device.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.web.ApiException;
import com.netguardian.device.client.Clients.SiblingClient;
import com.netguardian.device.domain.Entities.DeviceInterface;
import com.netguardian.device.domain.Entities.DeviceStatus;
import com.netguardian.device.domain.Entities.NetworkDevice;
import com.netguardian.device.domain.Entities.NetworkLink;
import com.netguardian.device.domain.Repositories.DeviceRepository;
import com.netguardian.device.domain.Repositories.InterfaceRepository;
import com.netguardian.device.domain.Repositories.LinkRepository;
import com.netguardian.device.web.Dtos.LinkRequest;
import com.netguardian.device.web.Dtos.Topology;
import com.netguardian.device.web.Dtos.TopologyLink;
import com.netguardian.device.web.Dtos.TopologyNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Documented topology: stored links only — never inferred from addressing. */
@Service
public class TopologyService {

    private final DeviceRepository devices;
    private final InterfaceRepository interfaces;
    private final LinkRepository links;
    private final SiblingClient siblings;
    private final AuditService audit;

    public TopologyService(DeviceRepository devices, InterfaceRepository interfaces, LinkRepository links, SiblingClient siblings, AuditService audit) {
        this.devices = devices;
        this.interfaces = interfaces;
        this.links = links;
        this.siblings = siblings;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Topology get() {
        var metrics = siblings.metricsSummary();
        List<TopologyNode> nodes = devices.findAll().stream().map(d -> {
            var m = metrics.get(d.getId());
            return new TopologyNode(d.getId(), d.getName(), d.getIpAddress(), d.getType(), effective(d),
                    d.getSite() == null ? null : d.getSite().getId(), d.getSite() == null ? null : d.getSite().getName(),
                    d.getSegment() == null ? null : d.getSegment().getId(), d.getSegment() == null ? null : d.getSegment().getName(),
                    m == null ? null : m.cpuUtilPct(), m == null ? null : m.availabilityPct24h(), d.getEnvironment());
        }).toList();
        List<TopologyLink> out = links.findAllWithEndpoints().stream().map(l -> new TopologyLink(l.getId(), l.getSource().getId(), l.getTarget().getId(),
                l.getSourceInterface() == null ? null : l.getSourceInterface().getName(),
                l.getTargetInterface() == null ? null : l.getTargetInterface().getName(),
                l.getLinkType(), l.getBandwidthBps(), linkStatus(l))).toList();
        return new Topology(nodes, out);
    }

    /**
     * Link status from both endpoints and, when known, the interfaces' operational state:
     * DOWN if an endpoint or interface is down, DEGRADED if an endpoint is in WARNING, UNKNOWN if not monitored.
     */
    static String linkStatus(NetworkLink l) {
        DeviceStatus a = effective(l.getSource());
        DeviceStatus b = effective(l.getTarget());
        if (a == DeviceStatus.DOWN || b == DeviceStatus.DOWN || ifDown(l.getSourceInterface()) || ifDown(l.getTargetInterface())) return "DOWN";
        if (a == DeviceStatus.WARNING || b == DeviceStatus.WARNING) return "DEGRADED";
        if (a == DeviceStatus.UNKNOWN || b == DeviceStatus.UNKNOWN) return "UNKNOWN";
        return "UP";
    }

    private static boolean ifDown(DeviceInterface i) {
        return i != null && "UP".equals(i.getAdminStatus()) && !"UP".equals(i.getOperStatus()) && !"UNKNOWN".equals(i.getOperStatus());
    }

    private static DeviceStatus effective(NetworkDevice d) {
        return d.isMonitoringEnabled() ? d.getStatus() : DeviceStatus.UNKNOWN;
    }

    @Transactional
    public TopologyLink create(LinkRequest req) {
        if (req.sourceDeviceId().equals(req.targetDeviceId())) throw ApiException.badRequest("A link needs two different devices.", "targetDeviceId", "Same as source");
        NetworkDevice a = devices.findById(req.sourceDeviceId()).orElseThrow(() -> ApiException.badRequest("Unknown source device.", "sourceDeviceId", "Unknown"));
        NetworkDevice b = devices.findById(req.targetDeviceId()).orElseThrow(() -> ApiException.badRequest("Unknown target device.", "targetDeviceId", "Unknown"));
        if (links.existsBetween(a.getId(), b.getId()) && req.sourceInterface() == null && req.targetInterface() == null) {
            throw ApiException.conflict("This link is already documented.");
        }
        NetworkLink l = new NetworkLink(a, b, req.linkType());
        l.setBandwidthBps(req.bandwidthBps());
        l.setDescription(req.description());
        if (req.sourceInterface() != null) l.setSourceInterface(interfaces.findByDeviceIdAndName(a.getId(), req.sourceInterface()).orElse(null));
        if (req.targetInterface() != null) l.setTargetInterface(interfaces.findByDeviceIdAndName(b.getId(), req.targetInterface()).orElse(null));
        l = links.saveAndFlush(l); // unique pair index → 409 via DataIntegrityViolationException
        audit.record("LINK_CREATED", "NetworkLink", l.getId().toString(), Map.of("source", a.getName(), "target", b.getName()));
        return new TopologyLink(l.getId(), a.getId(), b.getId(), req.sourceInterface(), req.targetInterface(), l.getLinkType(), l.getBandwidthBps(), linkStatus(l));
    }

    @Transactional
    public void delete(UUID id) {
        NetworkLink l = links.findById(id).orElseThrow(() -> ApiException.notFound("Link"));
        links.delete(l);
        audit.record("LINK_DELETED", "NetworkLink", id.toString());
    }
}
