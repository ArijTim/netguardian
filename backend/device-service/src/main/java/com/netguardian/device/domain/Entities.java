package com.netguardian.device.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA mapping of the inventory schema (V1__init_inventory.sql). Network types (inet, cidr, macaddr) are mapped
 * as String with an explicit column definition; the JDBC URL uses stringtype=unspecified so PostgreSQL casts them.
 */
public final class Entities {

    private Entities() {
    }

    public enum DeviceType { ROUTER, SWITCH, FIREWALL, SERVER, ACCESS_POINT, LINUX_HOST, VIRTUAL_MACHINE }
    public enum DeviceStatus { UP, DOWN, WARNING, UNKNOWN }
    public enum Environment { PRODUCTION, LAB }
    public enum SnmpVersion { V2C, V3 }
    public enum SecurityLevel { NO_AUTH_NO_PRIV, AUTH_NO_PRIV, AUTH_PRIV }
    public enum LinkType { ETHERNET, FIBER, WIRELESS, VPN, VIRTUAL }
    public enum DiscoveryStatus { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED }
    public enum HostStatus { NEW, IMPORTED, IGNORED, ALREADY_KNOWN }

    // ------------------------------------------------------------------ site / segment
    @Entity(name = "Site")
    @Table(name = "site")
    public static class Site {
        @Id private UUID id;
        @Column(nullable = false, length = 100) private String name;
        private String address;
        private String description;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;

        protected Site() { }
        public Site(String name, String address, String description) { this.id = UUID.randomUUID(); this.name = name; this.address = address; this.description = description; }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getAddress() { return address; }
        public void setAddress(String address) { this.address = address; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
    }

    @Entity(name = "NetworkSegment")
    @Table(name = "network_segment")
    public static class NetworkSegment {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "site_id") private Site site;
        @Column(nullable = false, length = 100) private String name;
        @Column(nullable = false, columnDefinition = "cidr") private String cidr;
        @Column(name = "vlan_id") private Short vlanId;
        private String description;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;

        protected NetworkSegment() { }
        public NetworkSegment(Site site, String name, String cidr, Short vlanId, String description) {
            this.id = UUID.randomUUID(); this.site = site; this.name = name; this.cidr = cidr; this.vlanId = vlanId; this.description = description;
        }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public Site getSite() { return site; }
        public void setSite(Site site) { this.site = site; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getCidr() { return cidr; }
        public void setCidr(String cidr) { this.cidr = cidr; }
        public Short getVlanId() { return vlanId; }
        public void setVlanId(Short vlanId) { this.vlanId = vlanId; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
    }

    // ------------------------------------------------------------------ credential
    /** Secrets are ciphertext (AES-256-GCM); they never leave this service except through /internal. */
    @Entity(name = "DeviceCredential")
    @Table(name = "device_credential")
    public static class DeviceCredential {
        @Id private UUID id;
        @Column(nullable = false, length = 100) private String name;
        @Enumerated(EnumType.STRING) @Column(name = "snmp_version", nullable = false, length = 4) private SnmpVersion snmpVersion;
        @Column(nullable = false) private int port = 161;
        @Column(name = "community_enc") private byte[] communityEnc;
        @Column(name = "v3_username", length = 64) private String v3Username;
        @Enumerated(EnumType.STRING) @Column(name = "security_level", length = 16) private SecurityLevel securityLevel;
        @Column(name = "auth_protocol", length = 8) private String authProtocol;
        @Column(name = "auth_key_enc") private byte[] authKeyEnc;
        @Column(name = "priv_protocol", length = 8) private String privProtocol;
        @Column(name = "priv_key_enc") private byte[] privKeyEnc;
        @Column(name = "key_version", nullable = false) private short keyVersion = 1;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;

        protected DeviceCredential() { }
        public DeviceCredential(String name, SnmpVersion version) { this.id = UUID.randomUUID(); this.name = name; this.snmpVersion = version; }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public SnmpVersion getSnmpVersion() { return snmpVersion; }
        public void setSnmpVersion(SnmpVersion snmpVersion) { this.snmpVersion = snmpVersion; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public byte[] getCommunityEnc() { return communityEnc; }
        public void setCommunityEnc(byte[] communityEnc) { this.communityEnc = communityEnc; }
        public String getV3Username() { return v3Username; }
        public void setV3Username(String v3Username) { this.v3Username = v3Username; }
        public SecurityLevel getSecurityLevel() { return securityLevel; }
        public void setSecurityLevel(SecurityLevel securityLevel) { this.securityLevel = securityLevel; }
        public String getAuthProtocol() { return authProtocol; }
        public void setAuthProtocol(String authProtocol) { this.authProtocol = authProtocol; }
        public byte[] getAuthKeyEnc() { return authKeyEnc; }
        public void setAuthKeyEnc(byte[] authKeyEnc) { this.authKeyEnc = authKeyEnc; }
        public String getPrivProtocol() { return privProtocol; }
        public void setPrivProtocol(String privProtocol) { this.privProtocol = privProtocol; }
        public byte[] getPrivKeyEnc() { return privKeyEnc; }
        public void setPrivKeyEnc(byte[] privKeyEnc) { this.privKeyEnc = privKeyEnc; }
        public short getKeyVersion() { return keyVersion; }
        public void setKeyVersion(short keyVersion) { this.keyVersion = keyVersion; }

        /** Never print secrets, even encrypted. */
        @Override public String toString() { return "DeviceCredential[" + name + ", " + snmpVersion + "]"; }
    }

    // ------------------------------------------------------------------ device
    @Entity(name = "NetworkDevice")
    @Table(name = "network_device")
    public static class NetworkDevice {
        @Id private UUID id;
        @Column(nullable = false, length = 128) private String name;
        @Column(name = "ip_address", nullable = false, columnDefinition = "inet") private String ipAddress;
        @Column(name = "mac_address", columnDefinition = "macaddr") private String macAddress;
        @Enumerated(EnumType.STRING) @Column(name = "device_type", nullable = false, length = 16) private DeviceType type;
        private String manufacturer;
        private String model;
        @Column(name = "operating_system") private String operatingSystem;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "site_id") private Site site;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "segment_id") private NetworkSegment segment;
        private String description;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "credential_id") private DeviceCredential credential;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private Environment environment = Environment.PRODUCTION;
        @Column(name = "monitoring_enabled", nullable = false) private boolean monitoringEnabled = true;
        @Enumerated(EnumType.STRING) @Column(name = "monitoring_status", nullable = false, length = 8) private DeviceStatus status = DeviceStatus.UNKNOWN;
        @Column(name = "last_successful_check") private Instant lastSuccessfulCheck;
        @Column(name = "last_status_change") private Instant lastStatusChange;
        @Column(name = "sys_name") private String sysName;
        @Column(name = "sys_descr") private String sysDescr;
        @Column(name = "sys_object_id", length = 128) private String sysObjectId;
        @Column(name = "sys_uptime_seconds") private Long sysUptimeSeconds;
        @Column(name = "created_by") private UUID createdBy;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;
        @Version private int version;

        protected NetworkDevice() { }
        public NetworkDevice(String name, String ipAddress, DeviceType type) { this.id = UUID.randomUUID(); this.name = name; this.ipAddress = ipAddress; this.type = type; }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); if (lastStatusChange == null) lastStatusChange = createdAt; }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getIpAddress() { return ipAddress; }
        public void setIpAddress(String ipAddress) { this.ipAddress = ipAddress; }
        public String getMacAddress() { return macAddress; }
        public void setMacAddress(String macAddress) { this.macAddress = macAddress; }
        public DeviceType getType() { return type; }
        public void setType(DeviceType type) { this.type = type; }
        public String getManufacturer() { return manufacturer; }
        public void setManufacturer(String manufacturer) { this.manufacturer = manufacturer; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getOperatingSystem() { return operatingSystem; }
        public void setOperatingSystem(String operatingSystem) { this.operatingSystem = operatingSystem; }
        public Site getSite() { return site; }
        public void setSite(Site site) { this.site = site; }
        public NetworkSegment getSegment() { return segment; }
        public void setSegment(NetworkSegment segment) { this.segment = segment; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public DeviceCredential getCredential() { return credential; }
        public void setCredential(DeviceCredential credential) { this.credential = credential; }
        public Environment getEnvironment() { return environment; }
        public void setEnvironment(Environment environment) { this.environment = environment; }
        public boolean isMonitoringEnabled() { return monitoringEnabled; }
        public void setMonitoringEnabled(boolean monitoringEnabled) { this.monitoringEnabled = monitoringEnabled; }
        public DeviceStatus getStatus() { return status; }
        public void setStatus(DeviceStatus status) { this.status = status; }
        public Instant getLastSuccessfulCheck() { return lastSuccessfulCheck; }
        public void setLastSuccessfulCheck(Instant lastSuccessfulCheck) { this.lastSuccessfulCheck = lastSuccessfulCheck; }
        public Instant getLastStatusChange() { return lastStatusChange; }
        public void setLastStatusChange(Instant lastStatusChange) { this.lastStatusChange = lastStatusChange; }
        public String getSysName() { return sysName; }
        public void setSysName(String sysName) { this.sysName = sysName; }
        public String getSysDescr() { return sysDescr; }
        public void setSysDescr(String sysDescr) { this.sysDescr = sysDescr; }
        public String getSysObjectId() { return sysObjectId; }
        public void setSysObjectId(String sysObjectId) { this.sysObjectId = sysObjectId; }
        public Long getSysUptimeSeconds() { return sysUptimeSeconds; }
        public void setSysUptimeSeconds(Long sysUptimeSeconds) { this.sysUptimeSeconds = sysUptimeSeconds; }
        public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }
        public Instant getCreatedAt() { return createdAt; }
        public Instant getUpdatedAt() { return updatedAt; }
        public int getVersion() { return version; }
    }

    @Entity(name = "DeviceInterface")
    @Table(name = "device_interface")
    public static class DeviceInterface {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "device_id") private NetworkDevice device;
        @Column(name = "if_index", nullable = false) private int ifIndex;
        @Column(nullable = false, length = 128) private String name;
        private String description;
        private String alias;
        @Column(name = "if_type") private Integer ifType;
        @Column(name = "speed_bps") private Long speedBps;
        @Column(name = "mac_address", columnDefinition = "macaddr") private String macAddress;
        private Integer mtu;
        @Column(name = "admin_status", nullable = false, length = 8) private String adminStatus = "UNKNOWN";
        @Column(name = "oper_status", nullable = false, length = 16) private String operStatus = "UNKNOWN";
        @Column(nullable = false) private boolean monitored = true;
        @Column(name = "last_change") private Instant lastChange;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;

        protected DeviceInterface() { }
        public DeviceInterface(NetworkDevice device, int ifIndex, String name) { this.id = UUID.randomUUID(); this.device = device; this.ifIndex = ifIndex; this.name = name; }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public NetworkDevice getDevice() { return device; }
        public int getIfIndex() { return ifIndex; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public String getAlias() { return alias; }
        public void setAlias(String alias) { this.alias = alias; }
        public Integer getIfType() { return ifType; }
        public void setIfType(Integer ifType) { this.ifType = ifType; }
        public Long getSpeedBps() { return speedBps; }
        public void setSpeedBps(Long speedBps) { this.speedBps = speedBps; }
        public String getMacAddress() { return macAddress; }
        public void setMacAddress(String macAddress) { this.macAddress = macAddress; }
        public Integer getMtu() { return mtu; }
        public void setMtu(Integer mtu) { this.mtu = mtu; }
        public String getAdminStatus() { return adminStatus; }
        public void setAdminStatus(String adminStatus) { this.adminStatus = adminStatus; }
        public String getOperStatus() { return operStatus; }
        public void setOperStatus(String operStatus) { this.operStatus = operStatus; }
        public boolean isMonitored() { return monitored; }
        public void setMonitored(boolean monitored) { this.monitored = monitored; }
        public Instant getLastChange() { return lastChange; }
        public void setLastChange(Instant lastChange) { this.lastChange = lastChange; }
    }

    @Entity(name = "NetworkLink")
    @Table(name = "network_link")
    public static class NetworkLink {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "source_device_id") private NetworkDevice source;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "source_interface_id") private DeviceInterface sourceInterface;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "target_device_id") private NetworkDevice target;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "target_interface_id") private DeviceInterface targetInterface;
        @Enumerated(EnumType.STRING) @Column(name = "link_type", nullable = false, length = 16) private LinkType linkType = LinkType.ETHERNET;
        @Column(name = "bandwidth_bps") private Long bandwidthBps;
        private String description;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;

        protected NetworkLink() { }
        public NetworkLink(NetworkDevice source, NetworkDevice target, LinkType type) { this.id = UUID.randomUUID(); this.source = source; this.target = target; this.linkType = type; }
        @PrePersist void prePersist() { createdAt = updatedAt = Instant.now(); }
        @PreUpdate void preUpdate() { updatedAt = Instant.now(); }
        public UUID getId() { return id; }
        public NetworkDevice getSource() { return source; }
        public NetworkDevice getTarget() { return target; }
        public DeviceInterface getSourceInterface() { return sourceInterface; }
        public void setSourceInterface(DeviceInterface i) { this.sourceInterface = i; }
        public DeviceInterface getTargetInterface() { return targetInterface; }
        public void setTargetInterface(DeviceInterface i) { this.targetInterface = i; }
        public LinkType getLinkType() { return linkType; }
        public Long getBandwidthBps() { return bandwidthBps; }
        public void setBandwidthBps(Long bandwidthBps) { this.bandwidthBps = bandwidthBps; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
    }

    // ------------------------------------------------------------------ discovery
    @Entity(name = "AuthorizedNetwork")
    @Table(name = "authorized_network")
    public static class AuthorizedNetwork {
        @Id private UUID id;
        @Column(nullable = false, columnDefinition = "cidr") private String cidr;
        @Column(nullable = false) private String description;
        @Column(name = "approved_by", nullable = false) private UUID approvedBy;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;

        protected AuthorizedNetwork() { }
        public AuthorizedNetwork(String cidr, String description, UUID approvedBy) { this.id = UUID.randomUUID(); this.cidr = cidr; this.description = description; this.approvedBy = approvedBy; }
        @PrePersist void prePersist() { createdAt = Instant.now(); }
        public UUID getId() { return id; }
        public String getCidr() { return cidr; }
        public String getDescription() { return description; }
        public Instant getCreatedAt() { return createdAt; }
    }

    @Entity(name = "DiscoveryJob")
    @Table(name = "discovery_job")
    public static class DiscoveryJob {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "authorized_network_id") private AuthorizedNetwork authorizedNetwork;
        @Column(nullable = false, columnDefinition = "cidr") private String cidr;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private DiscoveryStatus status = DiscoveryStatus.QUEUED;
        @Column(name = "use_snmp", nullable = false) private boolean useSnmp;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "credential_id") private DeviceCredential credential;
        @Column(name = "timeout_ms", nullable = false) private int timeoutMs = 1000;
        @Column(name = "rate_limit_pps", nullable = false) private int rateLimitPps = 20;
        @Column(name = "total_hosts", nullable = false) private int totalHosts;
        @Column(name = "scanned_hosts", nullable = false) private int scannedHosts;
        @Column(name = "found_hosts", nullable = false) private int foundHosts;
        @Column(name = "requested_by", nullable = false) private UUID requestedBy;
        @Column(name = "error_message") private String errorMessage;
        @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
        @Column(name = "started_at") private Instant startedAt;
        @Column(name = "finished_at") private Instant finishedAt;

        protected DiscoveryJob() { }
        public DiscoveryJob(AuthorizedNetwork net, String cidr, UUID requestedBy) { this.id = UUID.randomUUID(); this.authorizedNetwork = net; this.cidr = cidr; this.requestedBy = requestedBy; }
        @PrePersist void prePersist() { createdAt = Instant.now(); }
        public UUID getId() { return id; }
        public String getCidr() { return cidr; }
        public DiscoveryStatus getStatus() { return status; }
        public void setStatus(DiscoveryStatus status) { this.status = status; }
        public boolean isUseSnmp() { return useSnmp; }
        public void setUseSnmp(boolean useSnmp) { this.useSnmp = useSnmp; }
        public DeviceCredential getCredential() { return credential; }
        public void setCredential(DeviceCredential credential) { this.credential = credential; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public int getRateLimitPps() { return rateLimitPps; }
        public void setRateLimitPps(int rateLimitPps) { this.rateLimitPps = rateLimitPps; }
        public int getTotalHosts() { return totalHosts; }
        public void setTotalHosts(int totalHosts) { this.totalHosts = totalHosts; }
        public int getScannedHosts() { return scannedHosts; }
        public void setScannedHosts(int scannedHosts) { this.scannedHosts = scannedHosts; }
        public int getFoundHosts() { return foundHosts; }
        public void setFoundHosts(int foundHosts) { this.foundHosts = foundHosts; }
        public String getErrorMessage() { return errorMessage; }
        public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
        public Instant getCreatedAt() { return createdAt; }
        public Instant getStartedAt() { return startedAt; }
        public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
        public Instant getFinishedAt() { return finishedAt; }
        public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }
    }

    @Entity(name = "DiscoveredHost")
    @Table(name = "discovered_host")
    public static class DiscoveredHost {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "job_id") private DiscoveryJob job;
        @Column(name = "ip_address", nullable = false, columnDefinition = "inet") private String ipAddress;
        @Column(name = "mac_address", columnDefinition = "macaddr") private String macAddress;
        private String hostname;
        @Column(name = "rtt_ms", precision = 10, scale = 3) private BigDecimal rttMs;
        @Column(name = "sys_name") private String sysName;
        @Column(name = "sys_descr") private String sysDescr;
        @Column(name = "sys_object_id", length = 128) private String sysObjectId;
        private String vendor;
        @Enumerated(EnumType.STRING) @Column(name = "suggested_type", length = 16) private DeviceType suggestedType;
        @Column(name = "type_confidence", length = 8) private String typeConfidence;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) private HostStatus status = HostStatus.NEW;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "imported_device_id") private NetworkDevice importedDevice;
        @Column(name = "discovered_at", nullable = false) private Instant discoveredAt;

        protected DiscoveredHost() { }
        public DiscoveredHost(DiscoveryJob job, String ip) { this.id = UUID.randomUUID(); this.job = job; this.ipAddress = ip; this.discoveredAt = Instant.now(); }
        public UUID getId() { return id; }
        public DiscoveryJob getJob() { return job; }
        public String getIpAddress() { return ipAddress; }
        public String getMacAddress() { return macAddress; }
        public void setMacAddress(String macAddress) { this.macAddress = macAddress; }
        public String getHostname() { return hostname; }
        public void setHostname(String hostname) { this.hostname = hostname; }
        public BigDecimal getRttMs() { return rttMs; }
        public void setRttMs(BigDecimal rttMs) { this.rttMs = rttMs; }
        public String getSysName() { return sysName; }
        public void setSysName(String sysName) { this.sysName = sysName; }
        public String getSysDescr() { return sysDescr; }
        public void setSysDescr(String sysDescr) { this.sysDescr = sysDescr; }
        public String getSysObjectId() { return sysObjectId; }
        public void setSysObjectId(String sysObjectId) { this.sysObjectId = sysObjectId; }
        public String getVendor() { return vendor; }
        public void setVendor(String vendor) { this.vendor = vendor; }
        public DeviceType getSuggestedType() { return suggestedType; }
        public void setSuggestedType(DeviceType suggestedType) { this.suggestedType = suggestedType; }
        public String getTypeConfidence() { return typeConfidence; }
        public void setTypeConfidence(String typeConfidence) { this.typeConfidence = typeConfidence; }
        public HostStatus getStatus() { return status; }
        public void setStatus(HostStatus status) { this.status = status; }
        public void setImportedDevice(NetworkDevice d) { this.importedDevice = d; }
    }
}
