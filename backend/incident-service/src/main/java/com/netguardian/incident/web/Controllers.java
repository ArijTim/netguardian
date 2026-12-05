package com.netguardian.incident.web;

import com.netguardian.common.security.Roles;
import com.netguardian.common.web.PageResponse;
import com.netguardian.incident.domain.Entities.AlertStatus;
import com.netguardian.incident.domain.Entities.IncidentStatus;
import com.netguardian.incident.domain.Entities.Severity;
import com.netguardian.incident.service.AlertService;
import com.netguardian.incident.service.AlertService.AlertQuery;
import com.netguardian.incident.service.IncidentService;
import com.netguardian.incident.service.IncidentService.IncidentQuery;
import com.netguardian.incident.web.Dtos.AlertDto;
import com.netguardian.incident.web.Dtos.AlertSignal;
import com.netguardian.incident.web.Dtos.AssignRequest;
import com.netguardian.incident.web.Dtos.CommentDto;
import com.netguardian.incident.web.Dtos.CommentRequest;
import com.netguardian.incident.web.Dtos.CreateIncidentRequest;
import com.netguardian.incident.web.Dtos.IncidentDetailDto;
import com.netguardian.incident.web.Dtos.IncidentDto;
import com.netguardian.incident.web.Dtos.IncidentStats;
import com.netguardian.incident.web.Dtos.LinkAlertRequest;
import com.netguardian.incident.web.Dtos.PatchIncidentRequest;
import com.netguardian.incident.web.Dtos.SeverityRequest;
import com.netguardian.incident.web.Dtos.StatusRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

public final class Controllers {

    private Controllers() {
    }

    @RestController
    @RequestMapping("/incidents")
    public static class IncidentController {
        private final IncidentService service;

        public IncidentController(IncidentService service) {
            this.service = service;
        }

        @GetMapping
        @PreAuthorize(Roles.CAN_READ)
        public PageResponse<IncidentDto> list(@RequestParam(required = false) List<IncidentStatus> status,
                                              @RequestParam(required = false) Severity severity, @RequestParam(required = false) UUID deviceId,
                                              @RequestParam(required = false) UUID assigneeId,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                              @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size, @RequestParam(required = false) String sort) {
            return service.list(new IncidentQuery(status, severity, deviceId, assigneeId, from, to, q, page, size, sort));
        }

        @GetMapping("/stats")
        @PreAuthorize(Roles.CAN_READ)
        public IncidentStats stats(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
            Instant t = to == null ? Instant.now() : to;
            return service.stats(from == null ? t.minus(Duration.ofDays(30)) : from, t);
        }

        @GetMapping("/{id}")
        @PreAuthorize(Roles.CAN_READ)
        public IncidentDetailDto get(@PathVariable UUID id) {
            return service.get(id);
        }

        @PostMapping
        @PreAuthorize(Roles.CAN_OPERATE)
        @ResponseStatus(HttpStatus.CREATED)
        public IncidentDto create(@Valid @RequestBody CreateIncidentRequest req) {
            return service.create(req);
        }

        @PatchMapping("/{id}")
        @PreAuthorize(Roles.CAN_OPERATE)
        public IncidentDetailDto patch(@PathVariable UUID id, @Valid @RequestBody PatchIncidentRequest req) {
            return service.patch(id, req);
        }

        @PostMapping("/{id}/status")
        @PreAuthorize(Roles.CAN_OPERATE)
        public IncidentDetailDto status(@PathVariable UUID id, @Valid @RequestBody StatusRequest req) {
            return service.changeStatus(id, req.status(), req.note());
        }

        @PostMapping("/{id}/severity")
        @PreAuthorize(Roles.CAN_OPERATE)
        public IncidentDetailDto severity(@PathVariable UUID id, @Valid @RequestBody SeverityRequest req) {
            return service.changeSeverity(id, req.severity(), req.reason());
        }

        @PostMapping("/{id}/assign")
        @PreAuthorize(Roles.CAN_OPERATE)
        public IncidentDetailDto assign(@PathVariable UUID id, @RequestBody AssignRequest req) {
            return service.assign(id, req.assigneeId());
        }

        @GetMapping("/{id}/comments")
        @PreAuthorize(Roles.CAN_READ)
        public List<CommentDto> comments(@PathVariable UUID id) {
            return service.get(id).comments();
        }

        @PostMapping("/{id}/comments")
        @PreAuthorize(Roles.CAN_OPERATE)
        @ResponseStatus(HttpStatus.CREATED)
        public CommentDto comment(@PathVariable UUID id, @Valid @RequestBody CommentRequest req) {
            return service.addComment(id, req.body());
        }

        @PutMapping("/{id}/comments/{commentId}")
        @PreAuthorize(Roles.CAN_OPERATE)
        public CommentDto editComment(@PathVariable UUID id, @PathVariable UUID commentId, @Valid @RequestBody CommentRequest req) {
            return service.editComment(id, commentId, req.body());
        }

        @DeleteMapping("/{id}/comments/{commentId}")
        @PreAuthorize(Roles.CAN_OPERATE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void deleteComment(@PathVariable UUID id, @PathVariable UUID commentId) {
            service.deleteComment(id, commentId);
        }
    }

    @RestController
    @RequestMapping("/alerts")
    public static class AlertController {
        private final AlertService service;

        public AlertController(AlertService service) {
            this.service = service;
        }

        @GetMapping
        @PreAuthorize(Roles.CAN_READ)
        public PageResponse<AlertDto> list(@RequestParam(required = false) AlertStatus status, @RequestParam(required = false) Severity severity,
                                           @RequestParam(required = false) UUID deviceId,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size,
                                           @RequestParam(required = false) String sort) {
            return service.list(new AlertQuery(status, severity, deviceId, from, to, page, size, sort));
        }

        @PostMapping("/{id}/acknowledge")
        @PreAuthorize(Roles.CAN_OPERATE)
        public AlertDto acknowledge(@PathVariable UUID id) {
            return service.acknowledge(id);
        }

        @PostMapping("/{id}/resolve")
        @PreAuthorize(Roles.CAN_OPERATE)
        public AlertDto resolve(@PathVariable UUID id) {
            return service.resolve(id);
        }

        /** Without body: create an incident from the alert. With {incidentId}: link to an existing incident. */
        @PostMapping("/{id}/incident")
        @PreAuthorize(Roles.CAN_OPERATE)
        public ResponseEntity<?> incident(@PathVariable UUID id, @RequestBody(required = false) LinkAlertRequest req) {
            if (req != null && req.incidentId() != null) return ResponseEntity.ok(service.linkToIncident(id, req.incidentId()));
            return ResponseEntity.status(HttpStatus.CREATED).body(service.createIncident(id));
        }
    }

    /** Service-to-service endpoints (X-Internal-Token; never routed by the gateway). */
    @RestController
    @RequestMapping("/internal")
    public static class InternalController {
        private final AlertService alerts;
        private final IncidentService incidents;

        public InternalController(AlertService alerts, IncidentService incidents) {
            this.alerts = alerts;
            this.incidents = incidents;
        }

        @PostMapping("/alerts")
        public AlertDto signal(@Valid @RequestBody AlertSignal signal) {
            return alerts.signal(signal);
        }

        @PostMapping("/alerts/{fingerprint}/resolve")
        public ResponseEntity<Void> clear(@PathVariable String fingerprint) {
            return alerts.clear(fingerprint) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
        }

        @GetMapping("/summary")
        public java.util.Map<String, Object> summary(@RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) Instant previousAt) {
            return incidents.summary(previousAt);
        }

        @GetMapping("/incidents/open-count")
        public long openCount(@RequestParam UUID deviceId) {
            return incidents.openCount(deviceId);
        }
    }
}
