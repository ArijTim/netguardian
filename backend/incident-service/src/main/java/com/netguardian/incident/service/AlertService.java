package com.netguardian.incident.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.web.ApiException;
import com.netguardian.common.web.PageResponse;
import com.netguardian.incident.domain.Entities.Alert;
import com.netguardian.incident.domain.Entities.AlertStatus;
import com.netguardian.incident.domain.Entities.DataSource;
import com.netguardian.incident.domain.Entities.EventType2;
import com.netguardian.incident.domain.Entities.Incident;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import com.netguardian.incident.domain.Entities.Origin;
import com.netguardian.incident.domain.Entities.Severity;
import com.netguardian.incident.domain.Repositories.AlertRepository;
import com.netguardian.incident.domain.Repositories.IncidentRepository;
import com.netguardian.incident.web.Dtos.AlertDto;
import com.netguardian.incident.web.Dtos.AlertSignal;
import com.netguardian.incident.web.Dtos.IncidentDto;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Alerts are signals; incidents are work. A repeated signal (same fingerprint, alert not yet resolved)
 * updates the existing alert — it never creates a duplicate.
 */
@Service
public class AlertService {

    public record AlertQuery(AlertStatus status, Severity severity, UUID deviceId, Instant from, Instant to, int page, int size, String sort) { }

    private final AlertRepository alerts;
    private final IncidentRepository incidents;
    private final IncidentService incidentService;
    private final AuditService audit;
    private final EntityManager em;
    private final Clock clock;

    public AlertService(AlertRepository alerts, IncidentRepository incidents, IncidentService incidentService, AuditService audit, EntityManager em, Clock clock) {
        this.alerts = alerts;
        this.incidents = incidents;
        this.incidentService = incidentService;
        this.audit = audit;
        this.em = em;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<AlertDto> list(AlertQuery q) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> params = new HashMap<>();
        if (q.status() != null) { where.append(" and a.status = :status"); params.put("status", q.status()); }
        if (q.severity() != null) { where.append(" and a.severity = :severity"); params.put("severity", q.severity()); }
        if (q.deviceId() != null) { where.append(" and a.deviceId = :deviceId"); params.put("deviceId", q.deviceId()); }
        if (q.from() != null) { where.append(" and a.lastSeenAt >= :from"); params.put("from", q.from()); }
        if (q.to() != null) { where.append(" and a.firstSeenAt <= :to"); params.put("to", q.to()); }
        String[] sp = (q.sort() == null || q.sort().isBlank() ? "lastSeenAt,desc" : q.sort()).split(",");
        String expr = switch (sp[0]) {
            case "severity" -> "case a.severity when 'CRITICAL' then 0 when 'HIGH' then 1 when 'WARNING' then 2 else 3 end";
            case "firstSeenAt" -> "a.firstSeenAt";
            case "occurrenceCount" -> "a.occurrenceCount";
            default -> "a.lastSeenAt";
        };
        String dir = sp.length > 1 && "desc".equalsIgnoreCase(sp[1]) ? "desc" : sp.length > 1 ? "asc" : "desc";
        int size = Math.min(Math.max(q.size(), 1), 200);
        int page = Math.max(q.page(), 0);
        var query = em.createQuery("select a from Alert a left join fetch a.incident" + where + " order by " + expr + " " + dir + ", a.lastSeenAt desc", Alert.class);
        var count = em.createQuery("select count(a) from Alert a" + where, Long.class);
        params.forEach((k, v) -> { query.setParameter(k, v); count.setParameter(k, v); });
        List<AlertDto> rows = query.setFirstResult(page * size).setMaxResults(size).getResultList().stream().map(AlertDto::of).toList();
        long total = count.getSingleResult();
        return new PageResponse<>(rows, page, size, total, (int) Math.max(1, Math.ceil(total / (double) size)));
    }

    @Transactional
    public AlertDto acknowledge(UUID id) {
        Alert a = find(id);
        if (a.getStatus() != AlertStatus.FIRING) {
            throw new ApiException(HttpStatus.CONFLICT, "Illegal transition", "Alert is already " + a.getStatus().name().toLowerCase() + ".");
        }
        a.acknowledge(CurrentUser.require().username(), clock.instant());
        return AlertDto.of(a);
    }

    @Transactional
    public AlertDto resolve(UUID id) {
        Alert a = find(id);
        if (a.getStatus() == AlertStatus.RESOLVED) throw new ApiException(HttpStatus.CONFLICT, "Illegal transition", "Alert is already resolved.");
        resolveInternal(a);
        return AlertDto.of(a);
    }

    @Transactional
    public IncidentDto createIncident(UUID alertId) {
        Alert a = find(alertId);
        if (a.getIncident() != null) throw ApiException.conflict("This alert is already linked to an incident.");
        Incident i = incidentService.createFromAlert(a, Origin.MANUAL);
        return IncidentDto.of(i, 1, clock.instant());
    }

    @Transactional
    public AlertDto linkToIncident(UUID alertId, UUID incidentId) {
        Alert a = find(alertId);
        if (a.getIncident() != null) throw ApiException.conflict("This alert is already linked to an incident.");
        Incident i = incidentService.find(incidentId);
        if (i.getStatus() == IncidentStatus.CLOSED) throw ApiException.conflict("A closed incident cannot be modified.");
        a.setIncident(i);
        incidentService.event(i, EventType2.ALERT_LINKED, null, null, Map.of("title", a.getTitle(), "alertId", a.getId().toString()));
        return AlertDto.of(a);
    }

    // ------------------------------------------------------------------ internal (monitoring-service)
    /** Upsert by fingerprint. Opens an incident automatically when the signal requests it and none exists yet. */
    @Transactional
    public AlertDto signal(AlertSignal s) {
        Instant now = clock.instant();
        Alert a = alerts.findOpenByFingerprint(s.fingerprint()).orElse(null);
        if (a != null) {
            a.repeat(now, s.severity(), s.observedValue());
        } else {
            a = new Alert(s.fingerprint(), s.source(), s.severity(), s.title(), now);
            a.setMessage(s.message());
            a.setDeviceId(s.deviceId());
            a.setDeviceName(s.deviceName());
            a.setInterfaceId(s.interfaceId());
            a.setMetricKey(s.metricKey());
            a.setObservedValue(s.observedValue());
            a.setThresholdValue(s.thresholdValue());
            a.setRuleId(s.ruleId());
            a.setAnomalyId(s.anomalyId());
            a.setDataSource(s.dataSource() == null ? DataSource.REAL : s.dataSource());
            a = alerts.saveAndFlush(a);
        }
        if (s.autoIncident() && a.getIncident() == null) incidentService.createFromAlert(a, Origin.AUTOMATIC);
        return AlertDto.of(a);
    }

    /** Condition cleared at the source. Idempotent. */
    @Transactional
    public boolean clear(String fingerprint) {
        return alerts.findOpenByFingerprint(fingerprint).map(a -> { resolveInternal(a); return true; }).orElse(false);
    }

    private void resolveInternal(Alert a) {
        a.resolve(clock.instant());
        if (a.getIncident() != null) {
            incidentService.event(a.getIncident(), EventType2.ALERT_RESOLVED, null, null, Map.of("title", a.getTitle(), "alertId", a.getId().toString()));
        }
        audit.record("ALERT_RESOLVED", "Alert", a.getId().toString());
    }

    private Alert find(UUID id) {
        return alerts.findById(id).orElseThrow(() -> ApiException.notFound("Alert"));
    }

    long countIncidents() {
        return incidents.count();
    }
}
