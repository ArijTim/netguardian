package com.netguardian.incident.service;

import com.netguardian.common.audit.AuditService;
import com.netguardian.common.security.CurrentUser;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import com.netguardian.common.web.PageResponse;
import com.netguardian.incident.config.IncidentConfig.UserDirectory;
import com.netguardian.incident.domain.Entities.Alert;
import com.netguardian.incident.domain.Entities.EventType2;
import com.netguardian.incident.domain.Entities.Incident;
import com.netguardian.incident.domain.Entities.IncidentComment;
import com.netguardian.incident.domain.Entities.IncidentEvent;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import com.netguardian.incident.domain.Entities.Origin;
import com.netguardian.incident.domain.Entities.Severity;
import com.netguardian.incident.domain.Repositories.AlertRepository;
import com.netguardian.incident.domain.Repositories.CommentRepository;
import com.netguardian.incident.domain.Repositories.EventRepository;
import com.netguardian.incident.domain.Repositories.IncidentRepository;
import com.netguardian.incident.web.Dtos.AlertDto;
import com.netguardian.incident.web.Dtos.CommentDto;
import com.netguardian.incident.web.Dtos.CreateIncidentRequest;
import com.netguardian.incident.web.Dtos.IncidentDetailDto;
import com.netguardian.incident.web.Dtos.IncidentDto;
import com.netguardian.incident.web.Dtos.IncidentStats;
import com.netguardian.incident.web.Dtos.PatchIncidentRequest;
import com.netguardian.incident.web.Dtos.TimelineEventDto;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentService {

    public record IncidentQuery(List<IncidentStatus> statuses, Severity severity, UUID deviceId, UUID assigneeId, Instant from, Instant to,
                                String q, int page, int size, String sort) { }

    /** Whitelisted sort keys → HQL expressions (semantic order, see API_CONTRACTS §Sort semantics). */
    private static final Map<String, String> SORTS = Map.of(
            "openedAt", "i.openedAt",
            "number", "i.number",
            "title", "lower(i.title)",
            "status", "i.status",
            "severity", "case i.severity when 'CRITICAL' then 0 when 'HIGH' then 1 when 'WARNING' then 2 else 3 end",
            "durationSeconds", "(coalesce(i.resolvedAt, current_timestamp) - i.openedAt)");

    private final IncidentRepository incidents;
    private final AlertRepository alerts;
    private final CommentRepository comments;
    private final EventRepository events;
    private final UserDirectory directory;
    private final AuditService audit;
    private final EntityManager em;
    private final Clock clock;

    public IncidentService(IncidentRepository incidents, AlertRepository alerts, CommentRepository comments, EventRepository events,
                           UserDirectory directory, AuditService audit, EntityManager em, Clock clock) {
        this.incidents = incidents;
        this.alerts = alerts;
        this.comments = comments;
        this.events = events;
        this.directory = directory;
        this.audit = audit;
        this.em = em;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ queries
    @Transactional(readOnly = true)
    public PageResponse<IncidentDto> list(IncidentQuery q) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> params = new HashMap<>();
        if (q.statuses() != null && !q.statuses().isEmpty()) { where.append(" and i.status in :statuses"); params.put("statuses", q.statuses()); }
        if (q.severity() != null) { where.append(" and i.severity = :severity"); params.put("severity", q.severity()); }
        if (q.deviceId() != null) { where.append(" and i.deviceId = :deviceId"); params.put("deviceId", q.deviceId()); }
        if (q.assigneeId() != null) { where.append(" and i.assigneeId = :assigneeId"); params.put("assigneeId", q.assigneeId()); }
        // from/to only restrict finished incidents: open work is always listed
        if (q.from() != null) { where.append(" and (i.status not in ('RESOLVED','CLOSED') or i.openedAt >= :from)"); params.put("from", q.from()); }
        if (q.to() != null) { where.append(" and (i.status not in ('RESOLVED','CLOSED') or i.openedAt <= :to)"); params.put("to", q.to()); }
        if (q.q() != null && !q.q().isBlank()) {
            String s = q.q().trim().toLowerCase().replace("inc-", "");
            where.append(" and (lower(i.title) like :q or lower(coalesce(i.deviceName, '')) like :q or cast(i.number as string) like :qn)");
            params.put("q", "%" + s.replace("%", "") + "%");
            params.put("qn", s.replaceFirst("^0+", "").replace("%", "") + "%");
        }
        String[] sp = (q.sort() == null || q.sort().isBlank() ? "openedAt,desc" : q.sort()).split(",");
        String expr = SORTS.getOrDefault(sp[0], "i.openedAt");
        String dir = sp.length > 1 && "asc".equalsIgnoreCase(sp[1]) ? "asc" : "desc";
        if (sp.length == 1 && SORTS.containsKey(sp[0])) dir = "asc";

        int size = Math.min(Math.max(q.size(), 1), 200);
        int page = Math.max(q.page(), 0);
        var query = em.createQuery("select i from Incident i" + where + " order by " + expr + " " + dir + ", i.openedAt desc", Incident.class);
        var count = em.createQuery("select count(i) from Incident i" + where, Long.class);
        params.forEach((k, v) -> { query.setParameter(k, v); count.setParameter(k, v); });
        List<Incident> rows = query.setFirstResult(page * size).setMaxResults(size).getResultList();
        long total = count.getSingleResult();
        Instant now = clock.instant();
        List<IncidentDto> content = rows.stream().map(i -> IncidentDto.of(i, alerts.countByIncidentId(i.getId()), now)).toList();
        return new PageResponse<>(content, page, size, total, (int) Math.max(1, Math.ceil(total / (double) size)));
    }

    @Transactional(readOnly = true)
    public IncidentDetailDto get(UUID id) {
        return detail(find(id));
    }

    @Transactional(readOnly = true)
    public long openCount(UUID deviceId) {
        return incidents.countByDeviceIdAndStatusIn(deviceId, List.of(IncidentStatus.OPEN, IncidentStatus.ACKNOWLEDGED, IncidentStatus.IN_PROGRESS));
    }

    /** KPIs for monitoring-service's overview: open now, open at a previous instant, firing alerts by severity. */
    @Transactional(readOnly = true)
    public Map<String, Object> summary(Instant previousAt) {
        long open = em.createQuery("select count(i) from Incident i where i.status not in ('RESOLVED','CLOSED')", Long.class).getSingleResult();
        long openAt = em.createQuery("select count(i) from Incident i where i.openedAt <= :t and (i.resolvedAt is null or i.resolvedAt > :t)", Long.class)
                .setParameter("t", previousAt).getSingleResult();
        boolean critical = em.createQuery("select count(i) from Incident i where i.status not in ('RESOLVED','CLOSED') and i.severity = 'CRITICAL'", Long.class)
                .getSingleResult() > 0;
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        for (Severity s : Severity.values()) bySeverity.put(s.name(), 0L);
        em.createQuery("select a.severity, count(a) from Alert a where a.status <> 'RESOLVED' group by a.severity", Object[].class).getResultList()
                .forEach(r -> bySeverity.put(((Severity) r[0]).name(), (Long) r[1]));
        return Map.of("openIncidents", open, "openIncidentsAt", openAt, "criticalOpen", critical, "alertsBySeverity", bySeverity);
    }

    @Transactional(readOnly = true)
    public IncidentStats stats(Instant from, Instant to) {
        List<Incident> inRange = em.createQuery("select i from Incident i where i.openedAt between :f and :t", Incident.class)
                .setParameter("f", from).setParameter("t", to).getResultList();
        long open = em.createQuery("select count(i) from Incident i where i.status not in ('RESOLVED','CLOSED')", Long.class).getSingleResult();
        Map<Severity, Long> bySeverity = new EnumMap<>(Severity.class);
        for (Severity s : Severity.values()) bySeverity.put(s, inRange.stream().filter(i -> i.getSeverity() == s).count());
        long mttr = Math.round(inRange.stream().filter(i -> i.getResolvedAt() != null)
                .mapToLong(i -> Duration.between(i.getOpenedAt(), i.getResolvedAt()).toMinutes()).average().orElse(0));
        Map<Instant, Long> perDay = new LinkedHashMap<>();
        for (Instant d = from.truncatedTo(ChronoUnit.DAYS); !d.isAfter(to); d = d.plus(1, ChronoUnit.DAYS)) perDay.put(d, 0L);
        inRange.forEach(i -> perDay.merge(i.getOpenedAt().truncatedTo(ChronoUnit.DAYS), 1L, Long::sum));
        List<Map<String, Object>> series = new ArrayList<>();
        perDay.forEach((d, n) -> series.add(Map.of("ts", d, "value", n)));
        return new IncidentStats(open, bySeverity, mttr, series);
    }

    // ------------------------------------------------------------------ commands
    @Transactional
    public IncidentDto create(CreateIncidentRequest req) {
        CurrentUser me = CurrentUser.require();
        Incident i = new Incident(req.title().trim(), req.severity(), Origin.MANUAL, clock.instant());
        i.setDescription(blank(req.description()));
        i.setDeviceId(req.deviceId());
        i.setDeviceName(blank(req.deviceName()));
        i.setCreatedBy(me.id(), me.username());
        i = incidents.saveAndFlush(i); // merge() for assigned ids: keep the managed copy
        em.refresh(i); // load the generated incident number
        event(i, EventType2.CREATED, null, IncidentStatus.OPEN.name(), Map.of("origin", "MANUAL"));
        if (req.assigneeId() != null) assignTo(i, req.assigneeId());
        audit.record("INCIDENT_CREATED", "Incident", ref(i));
        return IncidentDto.of(i, 0, clock.instant());
    }

    /** Opened by the system (auto-incident rule or operator "create from alert"). */
    @Transactional
    public Incident createFromAlert(Alert a, Origin origin) {
        // alert titles usually name the device already ("Device DOWN — core-sw-01"): do not repeat it
        String title = a.getDeviceName() == null || a.getTitle().contains(a.getDeviceName()) ? a.getTitle() : a.getTitle() + " — " + a.getDeviceName();
        Incident i = new Incident(title, a.getSeverity(), origin, clock.instant());
        i.setDescription(a.getMessage() != null ? a.getMessage() : "Created from a " + a.getSource().name().toLowerCase() + " alert.");
        i.setDeviceId(a.getDeviceId());
        i.setDeviceName(a.getDeviceName());
        CurrentUser.get().ifPresent(u -> i.setCreatedBy(u.id(), u.username()));
        Incident saved = incidents.saveAndFlush(i);
        em.refresh(saved);
        return linkNew(saved, a, origin);
    }

    private Incident linkNew(Incident i, Alert a, Origin origin) {
        event(i, EventType2.CREATED, null, IncidentStatus.OPEN.name(), Map.of("origin", origin.name()));
        a.setIncident(i);
        event(i, EventType2.ALERT_LINKED, null, null, Map.of("title", a.getTitle(), "alertId", a.getId().toString()));
        audit.record("INCIDENT_CREATED", "Incident", ref(i), Map.of("fromAlert", a.getId().toString()));
        return i;
    }

    @Transactional
    public IncidentDetailDto patch(UUID id, PatchIncidentRequest req) {
        Incident i = find(id);
        requireNotClosed(i);
        if (req.version() != i.getVersion()) throw ApiException.conflict("This incident changed since you loaded it. Reload and try again.");
        if (req.title() != null) i.setTitle(req.title().trim());
        if (req.description() != null) i.setDescription(blank(req.description()));
        return detail(i);
    }

    @Transactional
    public IncidentDetailDto changeStatus(UUID id, IncidentStatus to, String note) {
        Incident i = find(id);
        IncidentStatus from = i.getStatus();
        if (!IncidentStateMachine.canTransition(from, to)) {
            throw new ApiException(HttpStatus.CONFLICT, "Illegal transition", "Cannot move an incident from " + from + " to " + to + ".");
        }
        CurrentUser me = CurrentUser.require();
        if (to == IncidentStatus.RESOLVED && i.getAssigneeId() != null && !i.getAssigneeId().equals(me.id())
                && !me.hasRole(Roles.NETWORK_ADMIN)) {
            throw ApiException.forbidden("Only the assignee or an administrator can resolve this incident.");
        }
        Instant now = clock.instant();
        switch (to) {
            case ACKNOWLEDGED, IN_PROGRESS -> {
                if (i.getAcknowledgedAt() == null) i.setAcknowledgedAt(now);
                if (from == IncidentStatus.RESOLVED) i.setResolvedAt(null); // reopened
            }
            case RESOLVED -> {
                i.setResolvedAt(now);
                if (note != null && !note.isBlank()) i.setResolutionNote(note.trim());
            }
            case CLOSED -> i.setClosedAt(now);
            default -> { }
        }
        i.setStatus(to);
        event(i, EventType2.STATUS_CHANGED, from.name(), to.name(), note == null || note.isBlank() ? Map.of() : Map.of("note", note.trim()));
        audit.record("INCIDENT_STATUS_CHANGED", "Incident", ref(i), Map.of("from", from, "to", to));
        return detail(i);
    }

    @Transactional
    public IncidentDetailDto changeSeverity(UUID id, Severity severity, String reason) {
        Incident i = find(id);
        requireNotClosed(i);
        if (i.getSeverity() != severity) {
            event(i, EventType2.SEVERITY_CHANGED, i.getSeverity().name(), severity.name(), reason == null ? Map.of() : Map.of("reason", reason));
            i.setSeverity(severity);
        }
        return detail(i);
    }

    @Transactional
    public IncidentDetailDto assign(UUID id, UUID assigneeId) {
        Incident i = find(id);
        requireNotClosed(i);
        if (assigneeId == null) {
            if (i.getAssigneeId() != null) {
                event(i, EventType2.UNASSIGNED, i.getAssigneeUsername(), null, Map.of());
                i.assign(null, null, null);
            }
        } else {
            assignTo(i, assigneeId);
        }
        return detail(i);
    }

    @Transactional
    public CommentDto addComment(UUID id, String body) {
        Incident i = find(id);
        requireNotClosed(i);
        CurrentUser me = CurrentUser.require();
        IncidentComment c = comments.save(new IncidentComment(i, me.id(), me.username(), body.trim(), clock.instant()));
        event(i, EventType2.COMMENTED, null, null, Map.of("commentId", c.getId().toString()));
        return CommentDto.of(c);
    }

    @Transactional
    public CommentDto editComment(UUID incidentId, UUID commentId, String body) {
        IncidentComment c = comment(incidentId, commentId);
        if (!c.getAuthorId().equals(CurrentUser.require().id())) throw ApiException.forbidden("Only the author can edit a comment.");
        requireNotClosed(c.getIncident());
        c.edit(body.trim(), clock.instant());
        return CommentDto.of(c);
    }

    @Transactional
    public void deleteComment(UUID incidentId, UUID commentId) {
        IncidentComment c = comment(incidentId, commentId);
        CurrentUser me = CurrentUser.require();
        if (!c.getAuthorId().equals(me.id()) && !me.isAdmin()) throw ApiException.forbidden("Only the author or an administrator can delete a comment.");
        comments.delete(c);
    }

    // ------------------------------------------------------------------ helpers
    void event(Incident i, EventType2 type, String from, String to, Map<String, Object> details) {
        var actor = CurrentUser.get();
        events.save(new IncidentEvent(i, type, actor.map(CurrentUser::id).orElse(null), actor.map(CurrentUser::username).orElse("system"),
                from, to, details, clock.instant()));
    }

    private void assignTo(Incident i, UUID assigneeId) {
        var entry = directory.find(assigneeId).orElseThrow(() -> ApiException.rule("Invalid assignee", "This user does not exist."));
        if (!entry.canOwnIncidents()) throw ApiException.rule("Invalid assignee", "Incidents can only be assigned to active operators or administrators.");
        if (assigneeId.equals(i.getAssigneeId())) return;
        event(i, EventType2.ASSIGNED, i.getAssigneeUsername(), entry.username(), Map.of());
        i.assign(entry.id(), entry.username(), entry.fullName());
    }

    private IncidentDetailDto detail(Incident i) {
        incidents.flush();
        List<AlertDto> a = alerts.findByIncidentIdOrderByFirstSeenAt(i.getId()).stream().map(AlertDto::of).toList();
        List<CommentDto> c = comments.findByIncidentIdOrderByCreatedAt(i.getId()).stream().map(CommentDto::of).toList();
        List<TimelineEventDto> t = events.findByIncidentIdOrderByOccurredAtAscIdAsc(i.getId()).stream().map(TimelineEventDto::of).toList();
        return IncidentDetailDto.of(IncidentDto.of(i, a.size(), clock.instant()), i, a, c, t);
    }

    Incident find(UUID id) {
        return incidents.findById(id).orElseThrow(() -> ApiException.notFound("Incident"));
    }

    private IncidentComment comment(UUID incidentId, UUID commentId) {
        return comments.findById(commentId).filter(c -> c.getIncident().getId().equals(incidentId)).orElseThrow(() -> ApiException.notFound("Comment"));
    }

    private static void requireNotClosed(Incident i) {
        if (i.getStatus() == IncidentStatus.CLOSED) throw ApiException.conflict("A closed incident cannot be modified.");
    }

    static String ref(Incident i) {
        return "INC-" + String.format("%06d", i.getNumber() == null ? 0 : i.getNumber());
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
