package com.netguardian.incident.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;

/** JPA mapping of V1__init_incident.sql. */
public final class Entities {

    private Entities() {
    }

    public enum Severity {
        INFO, WARNING, HIGH, CRITICAL;

        /** 0 = most severe, used for the semantic sort `severity,asc` = CRITICAL first. */
        public int rank() {
            return 3 - ordinal();
        }
    }

    public enum IncidentStatus { OPEN, ACKNOWLEDGED, IN_PROGRESS, RESOLVED, CLOSED }
    public enum Origin { AUTOMATIC, MANUAL }
    public enum AlertSource { RULE, STATUS, ANOMALY, MANUAL }
    public enum AlertStatus { FIRING, ACKNOWLEDGED, RESOLVED }
    public enum DataSource { REAL, SIMULATED }
    public enum EventType2 { CREATED, STATUS_CHANGED, SEVERITY_CHANGED, ASSIGNED, UNASSIGNED, COMMENTED, ALERT_LINKED, ALERT_RESOLVED }

    @Entity(name = "Incident")
    @Table(name = "incident")
    public static class Incident {
        @Id private UUID id;
        @Generated(event = EventType.INSERT) @Column(insertable = false, updatable = false) private Long number;
        @Column(nullable = false, length = 200) private String title;
        private String description;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 8) private Severity severity;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 12) private IncidentStatus status = IncidentStatus.OPEN;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10) private Origin origin;
        @Column(name = "device_id") private UUID deviceId;
        @Column(name = "device_name", length = 128) private String deviceName;
        @Column(name = "assignee_id") private UUID assigneeId;
        @Column(name = "assignee_username", length = 50) private String assigneeUsername;
        @Column(name = "assignee_full_name", length = 120) private String assigneeFullName;
        @Column(name = "created_by_id") private UUID createdById;
        @Column(name = "created_by_username", length = 50) private String createdByUsername;
        @Column(name = "resolution_note") private String resolutionNote;
        @Column(name = "opened_at", nullable = false) private Instant openedAt;
        @Column(name = "acknowledged_at") private Instant acknowledgedAt;
        @Column(name = "resolved_at") private Instant resolvedAt;
        @Column(name = "closed_at") private Instant closedAt;
        @Column(name = "updated_at", nullable = false) private Instant updatedAt;
        @Version private int version;

        protected Incident() { }

        public Incident(String title, Severity severity, Origin origin, Instant openedAt) {
            this.id = UUID.randomUUID();
            this.title = title;
            this.severity = severity;
            this.origin = origin;
            this.openedAt = openedAt;
        }

        @PrePersist @PreUpdate void touch() { updatedAt = Instant.now(); }

        public UUID getId() { return id; }
        public Long getNumber() { return number; }
        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public Severity getSeverity() { return severity; }
        public void setSeverity(Severity severity) { this.severity = severity; }
        public IncidentStatus getStatus() { return status; }
        public void setStatus(IncidentStatus status) { this.status = status; }
        public Origin getOrigin() { return origin; }
        public UUID getDeviceId() { return deviceId; }
        public void setDeviceId(UUID deviceId) { this.deviceId = deviceId; }
        public String getDeviceName() { return deviceName; }
        public void setDeviceName(String deviceName) { this.deviceName = deviceName; }
        public UUID getAssigneeId() { return assigneeId; }
        public String getAssigneeUsername() { return assigneeUsername; }
        public String getAssigneeFullName() { return assigneeFullName; }
        public void assign(UUID id, String username, String fullName) { this.assigneeId = id; this.assigneeUsername = username; this.assigneeFullName = fullName; }
        public UUID getCreatedById() { return createdById; }
        public String getCreatedByUsername() { return createdByUsername; }
        public void setCreatedBy(UUID id, String username) { this.createdById = id; this.createdByUsername = username; }
        public String getResolutionNote() { return resolutionNote; }
        public void setResolutionNote(String resolutionNote) { this.resolutionNote = resolutionNote; }
        public Instant getOpenedAt() { return openedAt; }
        public Instant getAcknowledgedAt() { return acknowledgedAt; }
        public void setAcknowledgedAt(Instant acknowledgedAt) { this.acknowledgedAt = acknowledgedAt; }
        public Instant getResolvedAt() { return resolvedAt; }
        public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
        public Instant getClosedAt() { return closedAt; }
        public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
        public int getVersion() { return version; }
    }

    @Entity(name = "Alert")
    @Table(name = "alert")
    public static class Alert {
        @Id private UUID id;
        @Column(nullable = false, length = 128) private String fingerprint;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10) private AlertSource source;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 8) private Severity severity;
        @Enumerated(EnumType.STRING) @Column(nullable = false, length = 12) private AlertStatus status = AlertStatus.FIRING;
        @Column(nullable = false, length = 200) private String title;
        private String message;
        @Column(name = "device_id") private UUID deviceId;
        @Column(name = "device_name", length = 128) private String deviceName;
        @Column(name = "interface_id") private UUID interfaceId;
        @Column(name = "metric_key", length = 64) private String metricKey;
        @Column(name = "observed_value") private Double observedValue;
        @Column(name = "threshold_value") private Double thresholdValue;
        @Column(name = "rule_id") private UUID ruleId;
        @Column(name = "anomaly_id") private UUID anomalyId;
        @Enumerated(EnumType.STRING) @Column(name = "data_source", nullable = false, length = 10) private DataSource dataSource = DataSource.REAL;
        @Column(name = "first_seen_at", nullable = false) private Instant firstSeenAt;
        @Column(name = "last_seen_at", nullable = false) private Instant lastSeenAt;
        @Column(name = "occurrence_count", nullable = false) private int occurrenceCount = 1;
        @Column(name = "acknowledged_by", length = 50) private String acknowledgedBy;
        @Column(name = "acknowledged_at") private Instant acknowledgedAt;
        @Column(name = "resolved_at") private Instant resolvedAt;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "incident_id") private Incident incident;

        protected Alert() { }

        public Alert(String fingerprint, AlertSource source, Severity severity, String title, Instant now) {
            this.id = UUID.randomUUID();
            this.fingerprint = fingerprint;
            this.source = source;
            this.severity = severity;
            this.title = title;
            this.firstSeenAt = this.lastSeenAt = now;
        }

        /** Same signal seen again: refresh instead of creating a duplicate; severity only escalates. */
        public void repeat(Instant now, Severity sev, Double observed) {
            lastSeenAt = now;
            occurrenceCount++;
            if (sev.compareTo(severity) > 0) severity = sev;
            if (observed != null) observedValue = observed;
        }

        public UUID getId() { return id; }
        public String getFingerprint() { return fingerprint; }
        public AlertSource getSource() { return source; }
        public Severity getSeverity() { return severity; }
        public AlertStatus getStatus() { return status; }
        public void setStatus(AlertStatus status) { this.status = status; }
        public String getTitle() { return title; }
        public String getMessage() { return message; }
        public void setMessage(String message) { this.message = message; }
        public UUID getDeviceId() { return deviceId; }
        public void setDeviceId(UUID deviceId) { this.deviceId = deviceId; }
        public String getDeviceName() { return deviceName; }
        public void setDeviceName(String deviceName) { this.deviceName = deviceName; }
        public UUID getInterfaceId() { return interfaceId; }
        public void setInterfaceId(UUID interfaceId) { this.interfaceId = interfaceId; }
        public String getMetricKey() { return metricKey; }
        public void setMetricKey(String metricKey) { this.metricKey = metricKey; }
        public Double getObservedValue() { return observedValue; }
        public void setObservedValue(Double observedValue) { this.observedValue = observedValue; }
        public Double getThresholdValue() { return thresholdValue; }
        public void setThresholdValue(Double thresholdValue) { this.thresholdValue = thresholdValue; }
        public void setRuleId(UUID ruleId) { this.ruleId = ruleId; }
        public void setAnomalyId(UUID anomalyId) { this.anomalyId = anomalyId; }
        public DataSource getDataSource() { return dataSource; }
        public void setDataSource(DataSource dataSource) { this.dataSource = dataSource; }
        public Instant getFirstSeenAt() { return firstSeenAt; }
        public Instant getLastSeenAt() { return lastSeenAt; }
        public int getOccurrenceCount() { return occurrenceCount; }
        public String getAcknowledgedBy() { return acknowledgedBy; }
        public void acknowledge(String by, Instant at) { this.acknowledgedBy = by; this.acknowledgedAt = at; this.status = AlertStatus.ACKNOWLEDGED; }
        public Instant getResolvedAt() { return resolvedAt; }
        public void resolve(Instant at) { this.status = AlertStatus.RESOLVED; this.resolvedAt = at; }
        public Incident getIncident() { return incident; }
        public void setIncident(Incident incident) { this.incident = incident; }
    }

    @Entity(name = "IncidentComment")
    @Table(name = "incident_comment")
    public static class IncidentComment {
        @Id private UUID id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "incident_id") private Incident incident;
        @Column(name = "author_id", nullable = false) private UUID authorId;
        @Column(name = "author_username", nullable = false, length = 50) private String authorUsername;
        @Column(nullable = false) private String body;
        @Column(name = "created_at", nullable = false) private Instant createdAt;
        @Column(name = "edited_at") private Instant editedAt;

        protected IncidentComment() { }

        public IncidentComment(Incident incident, UUID authorId, String authorUsername, String body, Instant now) {
            this.id = UUID.randomUUID();
            this.incident = incident;
            this.authorId = authorId;
            this.authorUsername = authorUsername;
            this.body = body;
            this.createdAt = now;
        }

        public UUID getId() { return id; }
        public Incident getIncident() { return incident; }
        public UUID getAuthorId() { return authorId; }
        public String getAuthorUsername() { return authorUsername; }
        public String getBody() { return body; }
        public void edit(String body, Instant at) { this.body = body; this.editedAt = at; }
        public Instant getCreatedAt() { return createdAt; }
        public Instant getEditedAt() { return editedAt; }
    }

    @Entity(name = "IncidentEvent")
    @Table(name = "incident_event")
    public static class IncidentEvent {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
        @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "incident_id") private Incident incident;
        @Enumerated(EnumType.STRING) @Column(name = "event_type", nullable = false, length = 20) private EventType2 type;
        @Column(name = "actor_id") private UUID actorId;
        @Column(name = "actor_username", length = 50) private String actorUsername;
        @Column(name = "from_value", length = 64) private String fromValue;
        @Column(name = "to_value", length = 64) private String toValue;
        @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb", nullable = false) private Map<String, Object> details = new HashMap<>();
        @Column(name = "occurred_at", nullable = false) private Instant occurredAt;

        protected IncidentEvent() { }

        public IncidentEvent(Incident incident, EventType2 type, UUID actorId, String actorUsername, String from, String to,
                             Map<String, Object> details, Instant at) {
            this.incident = incident;
            this.type = type;
            this.actorId = actorId;
            this.actorUsername = actorUsername;
            this.fromValue = from;
            this.toValue = to;
            this.details = details == null ? new HashMap<>() : new HashMap<>(details);
            this.occurredAt = at;
        }

        public Long getId() { return id; }
        public EventType2 getType() { return type; }
        public String getActorUsername() { return actorUsername; }
        public String getFromValue() { return fromValue; }
        public String getToValue() { return toValue; }
        public Map<String, Object> getDetails() { return details; }
        public Instant getOccurredAt() { return occurredAt; }
    }
}
