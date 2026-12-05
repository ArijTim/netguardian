package com.netguardian.incident.domain;

import com.netguardian.incident.domain.Entities.Alert;
import com.netguardian.incident.domain.Entities.AlertStatus;
import com.netguardian.incident.domain.Entities.Incident;
import com.netguardian.incident.domain.Entities.IncidentComment;
import com.netguardian.incident.domain.Entities.IncidentEvent;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public final class Repositories {

    private Repositories() {
    }

    public interface IncidentRepository extends JpaRepository<Incident, UUID> {
        long countByDeviceIdAndStatusIn(UUID deviceId, Collection<IncidentStatus> statuses);
    }

    public interface AlertRepository extends JpaRepository<Alert, UUID> {
        /** At most one non-resolved alert per fingerprint (partial unique index ux_alert_open_fingerprint). */
        @Query("select a from Alert a where a.fingerprint = :fp and a.status <> 'RESOLVED'")
        Optional<Alert> findOpenByFingerprint(@Param("fp") String fingerprint);

        List<Alert> findByIncidentIdOrderByFirstSeenAt(UUID incidentId);

        long countByIncidentId(UUID incidentId);

        long countByStatus(AlertStatus status);
    }

    public interface CommentRepository extends JpaRepository<IncidentComment, UUID> {
        List<IncidentComment> findByIncidentIdOrderByCreatedAt(UUID incidentId);
    }

    public interface EventRepository extends JpaRepository<IncidentEvent, Long> {
        List<IncidentEvent> findByIncidentIdOrderByOccurredAtAscIdAsc(UUID incidentId);
    }
}
