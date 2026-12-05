package com.netguardian.incident.service;

import static com.netguardian.incident.domain.Entities.IncidentStatus.ACKNOWLEDGED;
import static com.netguardian.incident.domain.Entities.IncidentStatus.CLOSED;
import static com.netguardian.incident.domain.Entities.IncidentStatus.IN_PROGRESS;
import static com.netguardian.incident.domain.Entities.IncidentStatus.OPEN;
import static com.netguardian.incident.domain.Entities.IncidentStatus.RESOLVED;
import static org.assertj.core.api.Assertions.assertThat;

import com.netguardian.incident.domain.Entities.Alert;
import com.netguardian.incident.domain.Entities.AlertSource;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import com.netguardian.incident.domain.Entities.Severity;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class IncidentStateMachineTest {

    @Test
    void forwardPathIsAllowed() {
        assertThat(IncidentStateMachine.canTransition(OPEN, ACKNOWLEDGED)).isTrue();
        assertThat(IncidentStateMachine.canTransition(ACKNOWLEDGED, IN_PROGRESS)).isTrue();
        assertThat(IncidentStateMachine.canTransition(IN_PROGRESS, RESOLVED)).isTrue();
        assertThat(IncidentStateMachine.canTransition(RESOLVED, CLOSED)).isTrue();
    }

    @Test
    void shortcutsAndReopenAreAllowed() {
        assertThat(IncidentStateMachine.canTransition(OPEN, RESOLVED)).isTrue();
        assertThat(IncidentStateMachine.canTransition(OPEN, IN_PROGRESS)).isTrue();
        assertThat(IncidentStateMachine.canTransition(RESOLVED, IN_PROGRESS)).isTrue();
    }

    @Test
    void illegalMovesAreRejected() {
        assertThat(IncidentStateMachine.canTransition(OPEN, CLOSED)).isFalse();
        assertThat(IncidentStateMachine.canTransition(IN_PROGRESS, ACKNOWLEDGED)).isFalse();
        assertThat(IncidentStateMachine.canTransition(RESOLVED, OPEN)).isFalse();
        for (IncidentStatus s : IncidentStatus.values()) assertThat(IncidentStateMachine.canTransition(CLOSED, s)).isFalse();
    }

    @Test
    void severityRankPutsCriticalFirst() {
        assertThat(Severity.CRITICAL.rank()).isLessThan(Severity.HIGH.rank());
        assertThat(Severity.INFO.rank()).isEqualTo(3);
    }

    @Test
    void repeatedAlertOnlyEscalatesSeverity() {
        Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
        Alert a = new Alert("dev|icmp.loss_pct|RULE", AlertSource.RULE, Severity.HIGH, "Loss", t0);
        a.repeat(t0.plusSeconds(60), Severity.WARNING, 7.0);
        assertThat(a.getSeverity()).isEqualTo(Severity.HIGH);
        a.repeat(t0.plusSeconds(120), Severity.CRITICAL, 30.0);
        assertThat(a.getSeverity()).isEqualTo(Severity.CRITICAL);
        assertThat(a.getOccurrenceCount()).isEqualTo(3);
        assertThat(a.getLastSeenAt()).isEqualTo(t0.plusSeconds(120));
        assertThat(a.getFirstSeenAt()).isEqualTo(t0);
    }
}
