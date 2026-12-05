package com.netguardian.incident.service;

import com.netguardian.incident.domain.Entities.IncidentStatus;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Legal incident transitions (mirrored by INCIDENT_TRANSITIONS in the frontend):
 * OPEN → ACKNOWLEDGED | IN_PROGRESS | RESOLVED; ACKNOWLEDGED → IN_PROGRESS | RESOLVED; IN_PROGRESS → RESOLVED;
 * RESOLVED → IN_PROGRESS (reopen) | CLOSED; CLOSED is final.
 */
public final class IncidentStateMachine {

    private static final Map<IncidentStatus, Set<IncidentStatus>> NEXT = new EnumMap<>(IncidentStatus.class);

    static {
        NEXT.put(IncidentStatus.OPEN, EnumSet.of(IncidentStatus.ACKNOWLEDGED, IncidentStatus.IN_PROGRESS, IncidentStatus.RESOLVED));
        NEXT.put(IncidentStatus.ACKNOWLEDGED, EnumSet.of(IncidentStatus.IN_PROGRESS, IncidentStatus.RESOLVED));
        NEXT.put(IncidentStatus.IN_PROGRESS, EnumSet.of(IncidentStatus.RESOLVED));
        NEXT.put(IncidentStatus.RESOLVED, EnumSet.of(IncidentStatus.IN_PROGRESS, IncidentStatus.CLOSED));
        NEXT.put(IncidentStatus.CLOSED, EnumSet.noneOf(IncidentStatus.class));
    }

    private IncidentStateMachine() {
    }

    public static boolean canTransition(IncidentStatus from, IncidentStatus to) {
        return NEXT.get(from).contains(to);
    }

    public static Set<IncidentStatus> next(IncidentStatus from) {
        return Set.copyOf(NEXT.get(from));
    }

    public static boolean isActive(IncidentStatus s) {
        return s != IncidentStatus.RESOLVED && s != IncidentStatus.CLOSED;
    }
}
