package com.netguardian.device.web;

import com.netguardian.device.domain.Entities.AuthorizedNetwork;
import com.netguardian.device.domain.Entities.DeviceCredential;
import com.netguardian.device.domain.Entities.DeviceInterface;
import com.netguardian.device.domain.Entities.DeviceStatus;
import com.netguardian.device.domain.Entities.DeviceType;
import com.netguardian.device.domain.Entities.DiscoveredHost;
import com.netguardian.device.domain.Entities.DiscoveryJob;
import com.netguardian.device.domain.Entities.Environment;
import com.netguardian.device.domain.Entities.LinkType;
import com.netguardian.device.domain.Entities.NetworkDevice;
import com.netguardian.device.domain.Entities.NetworkSegment;
import com.netguardian.device.domain.Entities.SecurityLevel;
import com.netguardian.device.domain.Entities.Site;
import com.netguardian.device.domain.Entities.SnmpVersion;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Shapes of docs/API_CONTRACTS.md (device-service section). */
public final class Dtos {

    private Dtos() {
    }

    public static final String NAME_REGEX = "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$";
    public static final String IPV4_REGEX = "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$";
    public static final String MAC_REGEX = "^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$";

    public record Ref(UUID id, String name) {
    }

    public record SegmentRef(UUID id, String name, String cidr) {
    }

    public record CredentialRef(UUID id, String name, SnmpVersion snmpVersion) {
    }

    public record DeviceDto(UUID id, String name, String ipAddress, String macAddress, DeviceType type, String manufacturer,
                            String model, String operatingSystem, Ref site, SegmentRef segment, String description,
                            CredentialRef credential, Environment environment, boolean monitoringEnabled, DeviceStatus status,
                            Instant lastSuccessfulCheck, Instant lastStatusChange, Instant createdAt, Instant updatedAt, int version) {
        public static DeviceDto of(NetworkDevice d) {
            return new DeviceDto(d.getId(), d.getName(), d.getIpAddress(), d.getMacAddress(), d.getType(), d.getManufacturer(),
                    d.getModel(), d.getOperatingSystem(),
                    d.getSite() == null ? null : new Ref(d.getSite().getId(), d.getSite().getName()),
                    d.getSegment() == null ? null : new SegmentRef(d.getSegment().getId(), d.getSegment().getName(), d.getSegment().getCidr()),
                    d.getDescription(),
                    d.getCredential() == null ? null : new CredentialRef(d.getCredential().getId(), d.getCredential().getName(), d.getCredential().getSnmpVersion()),
                    d.getEnvironment(), d.isMonitoringEnabled(), d.isMonitoringEnabled() ? d.getStatus() : DeviceStatus.UNKNOWN,
                    d.getLastSuccessfulCheck(), d.getLastStatusChange(), d.getCreatedAt(), d.getUpdatedAt(), d.getVersion());
        }
    }

    public record DeviceDetailDto(UUID id, String name, String ipAddress, String macAddress, DeviceType type, String manufacturer,
                                  String model, String operatingSystem, Ref site, SegmentRef segment, String description,
                                  CredentialRef credential, Environment environment, boolean monitoringEnabled, DeviceStatus status,
                                  Instant lastSuccessfulCheck, Instant lastStatusChange, Instant createdAt, Instant updatedAt, int version,
                                  String sysName, String sysDescr, String sysObjectId, Long uptimeSeconds, long interfaceCount, long openIncidentCount) {
        public static DeviceDetailDto of(NetworkDevice d, long interfaceCount, long openIncidents) {
            DeviceDto b = DeviceDto.of(d);
            return new DeviceDetailDto(b.id(), b.name(), b.ipAddress(), b.macAddress(), b.type(), b.manufacturer(), b.model(),
                    b.operatingSystem(), b.site(), b.segment(), b.description(), b.credential(), b.environment(), b.monitoringEnabled(),
                    b.status(), b.lastSuccessfulCheck(), b.lastStatusChange(), b.createdAt(), b.updatedAt(), b.version(),
                    d.getSysName(), d.getSysDescr(), d.getSysObjectId(), d.getSysUptimeSeconds(), interfaceCount, openIncidents);
        }
    }

    public record DeviceRequest(
            @NotBlank @Pattern(regexp = NAME_REGEX, message = "Letters, digits, dot, dash and underscore only") String name,
            @NotBlank @Pattern(regexp = IPV4_REGEX, message = "Enter a valid IPv4 address") String ipAddress,
            @Pattern(regexp = MAC_REGEX, message = "Format aa:bb:cc:dd:ee:ff") String macAddress,
            @NotNull DeviceType type,
            @Size(max = 100) String manufacturer,
            @Size(max = 100) String model,
            @Size(max = 150) String operatingSystem,
            UUID siteId, UUID segmentId,
            @Size(max = 2000) String description,
            UUID credentialId,
            @NotNull Environment environment,
            boolean monitoringEnabled,
            Integer version) {
    }

    public record InterfaceDto(UUID id, UUID deviceId, int ifIndex, String name, String description, String alias, Long speedBps,
                               String macAddress, String adminStatus, String operStatus, boolean monitored, Instant lastChange) {
        public static InterfaceDto of(DeviceInterface i) {
            return new InterfaceDto(i.getId(), i.getDevice().getId(), i.getIfIndex(), i.getName(), i.getDescription(), i.getAlias(),
                    i.getSpeedBps(), i.getMacAddress(), i.getAdminStatus(), i.getOperStatus(), i.isMonitored(), i.getLastChange());
        }
    }

    public record InterfacePatch(@NotNull Boolean monitored) {
    }

    public record SiteDto(UUID id, String name, String address, String description) {
        public static SiteDto of(Site s) {
            return new SiteDto(s.getId(), s.getName(), s.getAddress(), s.getDescription());
        }
    }

    public record SiteRequest(@NotBlank @Size(max = 100) String name, @Size(max = 255) String address, @Size(max = 2000) String description) {
    }

    public record SegmentDto(UUID id, String name, String cidr, Short vlanId, UUID siteId, String description) {
        public static SegmentDto of(NetworkSegment s) {
            return new SegmentDto(s.getId(), s.getName(), s.getCidr(), s.getVlanId(), s.getSite() == null ? null : s.getSite().getId(), s.getDescription());
        }
    }

    public record SegmentRequest(@NotBlank @Size(max = 100) String name, @NotBlank String cidr, @Min(1) @Max(4094) Short vlanId,
                                 UUID siteId, @Size(max = 2000) String description) {
    }

    public record CredentialSummary(UUID id, String name, SnmpVersion snmpVersion, int port, String v3Username, SecurityLevel securityLevel,
                                    String authProtocol, String privProtocol, boolean hasCommunity, boolean hasAuthKey, boolean hasPrivKey,
                                    long usedByDevices) {
        public static CredentialSummary of(DeviceCredential c, long used) {
            return new CredentialSummary(c.getId(), c.getName(), c.getSnmpVersion(), c.getPort(), c.getV3Username(), c.getSecurityLevel(),
                    c.getAuthProtocol(), c.getPrivProtocol(), c.getCommunityEnc() != null, c.getAuthKeyEnc() != null, c.getPrivKeyEnc() != null, used);
        }
    }

    /** Write-only secrets: an omitted secret on update keeps the stored one. */
    public record CredentialRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull SnmpVersion snmpVersion,
            @Min(1) @Max(65535) Integer port,
            @Size(max = 128) String community,
            @Size(max = 64) String v3Username,
            SecurityLevel securityLevel,
            @Pattern(regexp = "MD5|SHA|SHA224|SHA256|SHA384|SHA512") String authProtocol,
            @Size(max = 128) String authKey,
            @Pattern(regexp = "DES|AES128|AES192|AES256") String privProtocol,
            @Size(max = 128) String privKey) {
        @Override
        public String toString() { // never log secrets
            return "CredentialRequest[" + name + ", " + snmpVersion + "]";
        }
    }

    /** Decrypted credential — only ever returned on /internal/** to the monitoring pipeline. */
    public record CredentialSecret(UUID id, SnmpVersion version, int port, String community, String username, SecurityLevel securityLevel,
                                   String authProtocol, String authKey, String privProtocol, String privKey) {
        @Override
        public String toString() {
            return "CredentialSecret[" + id + "]";
        }

        /** Credential block of the collector API (camelCase keys, see python-monitoring SnmpCredential). */
        public java.util.Map<String, Object> collectorPayload() {
            var m = new java.util.HashMap<String, Object>();
            m.put("version", version.name());
            m.put("port", port);
            m.put("community", community);
            m.put("username", username);
            m.put("securityLevel", securityLevel == null ? null : securityLevel.name());
            m.put("authProtocol", authProtocol);
            m.put("authKey", authKey);
            m.put("privProtocol", privProtocol);
            m.put("privKey", privKey);
            return m;
        }
    }

    public record LinkRequest(@NotNull UUID sourceDeviceId, @NotNull UUID targetDeviceId, @Size(max = 128) String sourceInterface,
                              @Size(max = 128) String targetInterface, @NotNull LinkType linkType, @PositiveOrZero Long bandwidthBps,
                              @Size(max = 255) String description) {
    }

    public record TopologyNode(UUID deviceId, String name, String ipAddress, DeviceType type, DeviceStatus status, UUID siteId, String siteName,
                               UUID segmentId, String segmentName, Double cpuUtilPct, Double availabilityPct24h, Environment environment) {
    }

    public record TopologyLink(UUID id, UUID sourceDeviceId, UUID targetDeviceId, String sourceInterface, String targetInterface,
                               LinkType linkType, Long bandwidthBps, String status) {
    }

    public record Topology(List<TopologyNode> nodes, List<TopologyLink> links) {
    }

    public record AuthorizedNetworkDto(UUID id, String cidr, String description, Instant createdAt) {
        public static AuthorizedNetworkDto of(AuthorizedNetwork n) {
            return new AuthorizedNetworkDto(n.getId(), n.getCidr(), n.getDescription(), n.getCreatedAt());
        }
    }

    public record AuthorizedNetworkRequest(@NotBlank String cidr, @NotBlank @Size(max = 255) String description) {
    }

    public record DiscoveryRequest(@NotBlank String cidr, boolean useSnmp, UUID credentialId,
                                   @Min(100) @Max(10000) Integer timeoutMs, @Min(1) @Max(200) Integer rateLimitPps) {
    }

    public record DiscoveredHostDto(UUID id, String ipAddress, String macAddress, String hostname, Double rttMs, String sysName, String sysDescr,
                                    String vendor, DeviceType suggestedType, String typeConfidence, String status) {
        public static DiscoveredHostDto of(DiscoveredHost h) {
            return new DiscoveredHostDto(h.getId(), h.getIpAddress(), h.getMacAddress(), h.getHostname(), h.getRttMs() == null ? null : h.getRttMs().doubleValue(),
                    h.getSysName(), h.getSysDescr(), h.getVendor(), h.getSuggestedType(), h.getTypeConfidence(), h.getStatus().name());
        }
    }

    public record DiscoveryJobDto(UUID id, String cidr, String status, boolean useSnmp, int totalHosts, int scannedHosts, int foundHosts,
                                  Instant createdAt, Instant startedAt, Instant finishedAt, String errorMessage, List<DiscoveredHostDto> hosts) {
        public static DiscoveryJobDto of(DiscoveryJob j, List<DiscoveredHostDto> hosts) {
            return new DiscoveryJobDto(j.getId(), j.getCidr(), j.getStatus().name(), j.isUseSnmp(), j.getTotalHosts(), j.getScannedHosts(),
                    j.getFoundHosts(), j.getCreatedAt(), j.getStartedAt(), j.getFinishedAt(), j.getErrorMessage(), hosts);
        }
    }

    public record ImportHostRequest(@NotNull UUID hostId, @NotBlank @Pattern(regexp = NAME_REGEX) String name, @NotNull DeviceType type,
                                    UUID siteId, UUID credentialId) {
    }

    public record ImportRequest(@NotNull @Size(min = 1, max = 256) List<@jakarta.validation.Valid ImportHostRequest> hosts) {
    }

    public record ConnectivityTestResult(UUID deviceId, boolean reachable, int packetsSent, int packetsReceived, double packetLossPct,
                                         Double rttMinMs, Double rttAvgMs, Double rttMaxMs, Boolean snmpOk, String sysName, String error,
                                         Instant testedAt, String source) {
    }

    // ------------------------------------------------------------------ internal contracts
    public record MonitorableDevice(UUID id, String name, String ipAddress, DeviceType type, Environment environment, UUID credentialId) {
    }

    public record StatusUpdate(@NotNull DeviceStatus status, Instant lastSuccessfulCheck, Instant lastStatusChange) {
    }

    public record SnmpInventory(String sysName, String sysDescr, String sysObjectId, Long uptimeSeconds,
                                List<@jakarta.validation.Valid SnmpInterface> interfaces) {
    }

    public record SnmpInterface(@Min(1) int ifIndex, @NotBlank @Size(max = 128) String name, @Size(max = 255) String description,
                                @Size(max = 255) String alias, Integer ifType, Long speedBps, String macAddress, Integer mtu,
                                @Pattern(regexp = "UP|DOWN|TESTING|UNKNOWN") String adminStatus,
                                @Pattern(regexp = "UP|DOWN|TESTING|UNKNOWN|DORMANT|NOT_PRESENT|LOWER_LAYER_DOWN") String operStatus) {
    }
}
