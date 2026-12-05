package com.netguardian.incident.web;

import com.netguardian.incident.domain.Entities.Alert;
import com.netguardian.incident.domain.Entities.AlertSource;
import com.netguardian.incident.domain.Entities.AlertStatus;
import com.netguardian.incident.domain.Entities.DataSource;
import com.netguardian.incident.domain.Entities.Incident;
import com.netguardian.incident.domain.Entities.IncidentComment;
import com.netguardian.incident.domain.Entities.IncidentEvent;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import com.netguardian.incident.domain.Entities.Origin;
import com.netguardian.incident.domain.Entities.Severity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shapes of docs/API_CONTRACTS.md (incident-service section). */
public final class Dtos {

    private Dtos() {
    }

    public record UserSummary(UUID id, String username, String fullName) { }

    public record AlertDto(UUID id, String fingerprint, AlertSource source, Severity severity, AlertStatus status, String title, String message,
                           UUID deviceId, String deviceName, String metricKey, Double observedValue, Double thresholdValue,
                           Instant firstSeenAt, Instant lastSeenAt, int occurrenceCount, String acknowledgedBy, UUID incidentId,
                           Long incidentNumber, DataSource dataSource) {
        public static AlertDto of(Alert a) {
            Incident i = a.getIncident();
            return new AlertDto(a.getId(), a.getFingerprint(), a.getSource(), a.getSeverity(), a.getStatus(), a.getTitle(), a.getMessage(),
                    a.getDeviceId(), a.getDeviceName(), a.getMetricKey(), a.getObservedValue(), a.getThresholdValue(), a.getFirstSeenAt(),
                    a.getLastSeenAt(), a.getOccurrenceCount(), a.getAcknowledgedBy(), i == null ? null : i.getId(), i == null ? null : i.getNumber(),
                    a.getDataSource());
        }
    }

    public record IncidentDto(UUID id, long number, String title, Severity severity, IncidentStatus status, Origin origin, UUID deviceId,
                              String deviceName, UserSummary assignee, Instant openedAt, Instant acknowledgedAt, Instant resolvedAt,
                              Instant closedAt, long durationSeconds, long alertCount, int version) {
        public static IncidentDto of(Incident i, long alertCount, Instant now) {
            Instant end = i.getResolvedAt() != null ? i.getResolvedAt() : now;
            return new IncidentDto(i.getId(), i.getNumber() == null ? 0 : i.getNumber(), i.getTitle(), i.getSeverity(), i.getStatus(), i.getOrigin(),
                    i.getDeviceId(), i.getDeviceName(),
                    i.getAssigneeId() == null ? null : new UserSummary(i.getAssigneeId(), i.getAssigneeUsername(), i.getAssigneeFullName() == null ? i.getAssigneeUsername() : i.getAssigneeFullName()),
                    i.getOpenedAt(), i.getAcknowledgedAt(), i.getResolvedAt(), i.getClosedAt(),
                    Math.max(0, Duration.between(i.getOpenedAt(), end).getSeconds()), alertCount, i.getVersion());
        }
    }

    public record CommentDto(UUID id, UUID authorId, String authorUsername, String body, Instant createdAt, Instant editedAt) {
        public static CommentDto of(IncidentComment c) {
            return new CommentDto(c.getId(), c.getAuthorId(), c.getAuthorUsername(), c.getBody(), c.getCreatedAt(), c.getEditedAt());
        }
    }

    public record TimelineEventDto(long id, String type, String actor, String fromValue, String toValue, Map<String, Object> details, Instant occurredAt) {
        public static TimelineEventDto of(IncidentEvent e) {
            return new TimelineEventDto(e.getId(), e.getType().name(), e.getActorUsername() == null ? "system" : e.getActorUsername(),
                    e.getFromValue(), e.getToValue(), e.getDetails(), e.getOccurredAt());
        }
    }

    public record IncidentDetailDto(UUID id, long number, String title, Severity severity, IncidentStatus status, Origin origin, UUID deviceId,
                                    String deviceName, UserSummary assignee, Instant openedAt, Instant acknowledgedAt, Instant resolvedAt,
                                    Instant closedAt, long durationSeconds, long alertCount, int version, String description,
                                    String resolutionNote, String createdBy, List<AlertDto> alerts, List<CommentDto> comments,
                                    List<TimelineEventDto> timeline) {
        public static IncidentDetailDto of(IncidentDto b, Incident i, List<AlertDto> alerts, List<CommentDto> comments, List<TimelineEventDto> timeline) {
            return new IncidentDetailDto(b.id(), b.number(), b.title(), b.severity(), b.status(), b.origin(), b.deviceId(), b.deviceName(),
                    b.assignee(), b.openedAt(), b.acknowledgedAt(), b.resolvedAt(), b.closedAt(), b.durationSeconds(), alerts.size(), b.version(),
                    i.getDescription(), i.getResolutionNote(), i.getCreatedByUsername() == null ? "system" : i.getCreatedByUsername(),
                    alerts, comments, timeline);
        }
    }

    public record CreateIncidentRequest(@NotBlank @Size(max = 200) String title, @Size(max = 10000) String description, @NotNull Severity severity,
                                        UUID deviceId, @Size(max = 128) String deviceName, UUID assigneeId) { }

    public record PatchIncidentRequest(@Size(min = 1, max = 200) String title, @Size(max = 10000) String description, @NotNull Integer version) { }

    public record StatusRequest(@NotNull IncidentStatus status, @Size(max = 5000) String note) { }

    public record SeverityRequest(@NotNull Severity severity, @Size(max = 500) String reason) { }

    public record AssignRequest(UUID assigneeId) { }

    public record CommentRequest(@NotBlank @Size(max = 5000) String body) { }

    public record LinkAlertRequest(UUID incidentId) { }

    public record IncidentStats(long open, Map<Severity, Long> bySeverity, long mttrMinutes, List<Map<String, Object>> createdPerDay) { }

    /** Internal: raised by monitoring-service (rules, status changes, anomalies). */
    public record AlertSignal(@NotBlank @Size(max = 128) String fingerprint, @NotNull AlertSource source, @NotNull Severity severity,
                              @NotBlank @Size(max = 200) String title, @Size(max = 5000) String message, UUID deviceId,
                              @Size(max = 128) String deviceName, UUID interfaceId, @Size(max = 64) String metricKey, Double observedValue,
                              Double thresholdValue, UUID ruleId, UUID anomalyId, boolean autoIncident, DataSource dataSource) { }
}
