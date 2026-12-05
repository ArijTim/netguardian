package com.netguardian.common.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.netguardian.common.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes security-relevant actions to the service's own {@code audit_event} table (same shape in every schema).
 * Failures are logged, never propagated: auditing must not break the business operation.
 */
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public AuditService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record AuditEntry(long id, Instant occurredAt, String actorUsername, String action, String resourceType,
                             String resourceId, String clientIp, Map<String, Object> details) {
    }

    public void record(String action, String resourceType, String resourceId) {
        record(action, resourceType, resourceId, Map.of());
    }

    public void record(String action, String resourceType, String resourceId, Map<String, ?> details) {
        var user = CurrentUser.get();
        recordAs(user.map(CurrentUser::id).orElse(null), user.map(CurrentUser::username).orElse(null), action, resourceType, resourceId, details);
    }

    public void recordAs(UUID actorId, String actorUsername, String action, String resourceType, String resourceId, Map<String, ?> details) {
        try {
            jdbc.update("""
                    INSERT INTO audit_event (actor_id, actor_username, action, resource_type, resource_id, client_ip, details)
                    VALUES (?, ?, ?, ?, ?, CAST(? AS inet), CAST(? AS jsonb))""",
                    actorId, actorUsername, action, resourceType, resourceId, clientIp(), mapper.writeValueAsString(details));
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Audit write failed for {} {}: {}", action, resourceType, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public List<AuditEntry> latest(Instant from, Instant to, int limit) {
        return jdbc.query("""
                SELECT id, occurred_at, actor_username, action, resource_type, resource_id, host(client_ip) AS ip, details::text AS details
                FROM audit_event WHERE occurred_at BETWEEN ? AND ? ORDER BY occurred_at DESC LIMIT ?""",
                (rs, i) -> {
                    Map<String, Object> details;
                    try { details = mapper.readValue(rs.getString("details"), Map.class); } catch (JsonProcessingException e) { details = Map.of(); }
                    return new AuditEntry(rs.getLong("id"), rs.getTimestamp("occurred_at").toInstant(), rs.getString("actor_username"),
                            rs.getString("action"), rs.getString("resource_type"), rs.getString("resource_id"), rs.getString("ip"), details);
                }, Timestamp.from(from), Timestamp.from(to), limit);
    }

    private static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) return null;
        HttpServletRequest req = attrs.getRequest();
        // The gateway sets X-Forwarded-For; take the first hop only. Value is validated by the inet cast.
        String xff = req.getHeader("X-Forwarded-For");
        String ip = xff != null && !xff.isBlank() ? xff.split(",")[0].trim() : req.getRemoteAddr();
        return ip != null && ip.matches("[0-9a-fA-F:.]{2,45}") ? ip : null;
    }
}
