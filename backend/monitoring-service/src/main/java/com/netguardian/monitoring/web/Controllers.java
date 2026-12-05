package com.netguardian.monitoring.web;

import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import com.netguardian.common.web.PageResponse;
import com.netguardian.monitoring.config.MonitoringConfiguration.Siblings;
import com.netguardian.monitoring.service.EventStream;
import com.netguardian.monitoring.service.MetricStore;
import com.netguardian.monitoring.service.MonitoringService;
import com.netguardian.monitoring.web.Dtos.Anomaly;
import com.netguardian.monitoring.web.Dtos.CollectorHealth;
import com.netguardian.monitoring.web.Dtos.DeviceMetricsSummary;
import com.netguardian.monitoring.web.Dtos.DeviceMonitoringState;
import com.netguardian.monitoring.web.Dtos.InterfaceEvent;
import com.netguardian.monitoring.web.Dtos.InterfaceStatus;
import com.netguardian.monitoring.web.Dtos.MonitoringCheck;
import com.netguardian.monitoring.web.Dtos.MonitoringConfig;
import com.netguardian.monitoring.web.Dtos.MonitoringRule;
import com.netguardian.monitoring.web.Dtos.OverviewKpis;
import com.netguardian.monitoring.web.Dtos.RuleRequest;
import com.netguardian.monitoring.web.Dtos.Series;
import com.netguardian.monitoring.web.Dtos.StatusTransition;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public final class Controllers {

    private Controllers() {
    }

    static Instant[] range(Instant from, Instant to) {
        Instant t = to == null ? Instant.now() : to;
        Instant f = from == null ? t.minus(Duration.ofHours(24)) : from;
        if (!f.isBefore(t)) throw ApiException.badRequest("'from' must be before 'to'.", "from", "Must be before 'to'");
        if (Duration.between(f, t).compareTo(Duration.ofDays(400)) > 0) throw ApiException.badRequest("Range too long (max 400 days).", "from", "Max 400 days");
        return new Instant[] {f, t};
    }

    @RestController
    @RequestMapping("/monitoring")
    @Validated
    public static class MonitoringController {
        private final MonitoringService service;
        private final MetricStore metrics;
        private final Siblings siblings;
        private final EventStream stream;
        private final com.netguardian.monitoring.polling.PollingEngine engine;
        private final com.netguardian.monitoring.polling.RuleEvaluator ruleEvaluator;
        private final com.netguardian.monitoring.polling.AnomalyService anomalyService;

        public MonitoringController(MonitoringService service, MetricStore metrics, Siblings siblings, EventStream stream,
                                    com.netguardian.monitoring.polling.PollingEngine engine, com.netguardian.monitoring.polling.RuleEvaluator ruleEvaluator,
                                    com.netguardian.monitoring.polling.AnomalyService anomalyService) {
            this.anomalyService = anomalyService;
            this.service = service;
            this.metrics = metrics;
            this.siblings = siblings;
            this.stream = stream;
            this.engine = engine;
            this.ruleEvaluator = ruleEvaluator;
        }

        @GetMapping("/health")
        @PreAuthorize(Roles.CAN_READ)
        public CollectorHealth health() {
            return service.health();
        }

        @GetMapping("/overview")
        @PreAuthorize(Roles.CAN_READ)
        public OverviewKpis overview(@RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                     @RequestParam(required = false) String environment) {
            Instant[] r = range(from, to);
            return service.overview(r[0], r[1], environment);
        }

        @GetMapping("/devices/{id}/config")
        @PreAuthorize(Roles.CAN_READ)
        public MonitoringConfig config(@PathVariable UUID id) {
            return service.config(id);
        }

        @PutMapping("/devices/{id}/config")
        @PreAuthorize(Roles.CAN_MANAGE)
        public MonitoringConfig updateConfig(@PathVariable UUID id, @Valid @RequestBody MonitoringConfig cfg) {
            return service.updateConfig(id, cfg);
        }

        @GetMapping("/devices/{id}/state")
        @PreAuthorize(Roles.CAN_READ)
        public DeviceMonitoringState state(@PathVariable UUID id) {
            return service.state(id);
        }

        @GetMapping("/states")
        @PreAuthorize(Roles.CAN_READ)
        public List<DeviceMonitoringState> states() {
            return service.states();
        }

        @GetMapping("/devices/{id}/checks")
        @PreAuthorize(Roles.CAN_READ)
        public PageResponse<MonitoringCheck> checks(@PathVariable UUID id, @RequestParam(required = false) String type,
                                                    @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                                    @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                                    @RequestParam(defaultValue = "200") int size) {
            Instant[] r = range(from, to);
            List<MonitoringCheck> list = service.checks(id, type, r[0], r[1], size);
            return PageResponse.ofList(list, 0, Math.max(1, list.size()));
        }

        @GetMapping({"/transitions", "/devices/{id}/transitions"})
        @PreAuthorize(Roles.CAN_READ)
        public List<StatusTransition> transitions(@PathVariable(required = false) UUID id,
                                                  @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                                  @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                                  @RequestParam(required = false) String environment) {
            Instant[] r = range(from, to);
            return service.transitions(id, r[0], r[1], service.deviceIdsIn(environment));
        }

        /** Immediate ICMP check (and SNMP poll when configured); results arrive through the normal pipeline. */
        @PostMapping("/devices/{id}/poll-now")
        @PreAuthorize(Roles.CAN_OPERATE)
        @ResponseStatus(HttpStatus.ACCEPTED)
        public void pollNow(@PathVariable UUID id) {
            try {
                if (!engine.pollNow(id)) throw ApiException.notFound("Monitored device");
            } catch (ApiException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Poll failed", "The collector or device-service could not be reached.");
            }
        }

        @GetMapping("/metrics")
        @PreAuthorize(Roles.CAN_READ)
        public List<Series> metrics(@RequestParam(required = false) UUID deviceId, @RequestParam(required = false) UUID interfaceId,
                                    @RequestParam List<String> keys,
                                    @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                    @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to) {
            if (deviceId == null && interfaceId == null) throw ApiException.badRequest("deviceId or interfaceId is required.", "deviceId", "Required");
            if (keys.size() > 10) throw ApiException.badRequest("At most 10 keys.", "keys", "Max 10");
            Instant[] r = range(from, to);
            UUID dev = deviceId;
            if (interfaceId != null && dev == null) {
                dev = siblings.interfaces(null).orElse(List.of()).stream().filter(i -> i.id().equals(interfaceId)).findFirst()
                        .map(Dtos.SiblingInterface::deviceId).orElseThrow(() -> ApiException.notFound("Interface"));
            }
            return metrics.series(dev, interfaceId, keys, r[0], r[1], 160);
        }

        @GetMapping("/metrics/aggregate")
        @PreAuthorize(Roles.CAN_READ)
        public List<Series> aggregate(@RequestParam List<String> keys, @RequestParam(defaultValue = "avg") String agg,
                                      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                      @RequestParam(required = false) String environment, @RequestParam(defaultValue = "all") String scope) {
            if (!Set.of("avg", "p95", "sum", "max").contains(agg)) throw ApiException.badRequest("Unknown aggregation.", "agg", "avg, p95, sum or max");
            Instant[] r = range(from, to);
            Set<UUID> ids = service.deviceIdsIn(environment);
            if ("wan".equals(scope)) {
                // WAN/edge = interfaces of firewalls and routers (documented approximation, see API_CONTRACTS.md)
                Set<UUID> edge = siblings.devices().orElse(List.of()).stream().filter(d -> "FIREWALL".equals(d.type()) || "ROUTER".equals(d.type()))
                        .map(Dtos.SiblingDevice::id).collect(Collectors.toSet());
                ids = ids == null ? edge : ids.stream().filter(edge::contains).collect(Collectors.toSet());
            }
            Set<UUID> sel = ids;
            return keys.stream().map(k -> {
                var points = "availability_pct".equals(k) ? metrics.availabilitySeries(sel, r[0], r[1], 120)
                        : metrics.aggregate(k, agg, sel, k.startsWith("if."), r[0], r[1], 120);
                return new Series(k, MetricStore.UNITS.getOrDefault(k, ""), "availability_pct".equals(k) ? "REAL" : metrics.aggregateSource(k, sel, k.startsWith("if.")),
                        MetricStore.sourceTable(Duration.between(r[0], r[1])), "network", null, agg + "(" + k + ")", points);
            }).toList();
        }

        @GetMapping("/interfaces")
        @PreAuthorize(Roles.CAN_READ)
        public List<InterfaceStatus> interfaces(@RequestParam(required = false) UUID deviceId) {
            var list = siblings.interfaces(deviceId).orElseThrow(() ->
                    new ApiException(HttpStatus.BAD_GATEWAY, "Dependency unavailable", "device-service could not be reached."));
            var latest = metrics.latestInterfaceValues(list.stream().map(Dtos.SiblingInterface::id).toList());
            return list.stream().map(i -> {
                var l = latest.get(i.id());
                java.util.function.Function<String, Double> v = k -> l == null ? null : l.values().get(k);
                return new InterfaceStatus(i.id(), i.deviceId(), i.ifIndex(), i.name(), i.description(), i.alias(), i.speedBps(), i.macAddress(),
                        i.adminStatus(), i.operStatus(), i.monitored(), i.lastChange(), i.deviceName(), v.apply("if.in_bps"), v.apply("if.out_bps"),
                        v.apply("if.util_in_pct"), v.apply("if.util_out_pct"), v.apply("if.in_errors"), v.apply("if.out_errors"),
                        v.apply("if.in_discards"), v.apply("if.out_discards"), l == null ? null : l.lastSampleAt(), l == null ? null : l.source());
            }).toList();
        }

        @GetMapping("/interfaces/{id}/events")
        @PreAuthorize(Roles.CAN_READ)
        public List<InterfaceEvent> interfaceEvents(@PathVariable UUID id) {
            return service.interfaceEvents(id);
        }

        @GetMapping("/rules")
        @PreAuthorize(Roles.CAN_READ)
        public List<MonitoringRule> rules() {
            return service.rules();
        }

        @PostMapping("/rules")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.CREATED)
        public MonitoringRule createRule(@Valid @RequestBody RuleRequest req) {
            ruleEvaluator.invalidate();
            return service.saveRule(null, req);
        }

        @PutMapping("/rules/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        public MonitoringRule updateRule(@PathVariable UUID id, @Valid @RequestBody RuleRequest req) {
            ruleEvaluator.invalidate();
            return service.saveRule(id, req);
        }

        @DeleteMapping("/rules/{id}")
        @PreAuthorize(Roles.CAN_MANAGE)
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void deleteRule(@PathVariable UUID id) {
            service.deleteRule(id);
        }

        @GetMapping("/anomalies")
        @PreAuthorize(Roles.CAN_READ)
        public PageResponse<Anomaly> anomalies(@RequestParam(required = false) UUID deviceId, @RequestParam(required = false) String status,
                                               @RequestParam(required = false) String severity,
                                               @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                               @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                               @RequestParam(required = false) String environment) {
            Instant[] r = range(from, to);
            List<Anomaly> list = service.anomalies(deviceId, status, severity, r[0], service.deviceIdsIn(environment));
            return PageResponse.ofList(list, 0, Math.max(1, list.size()));
        }

        /** Runs the anomaly analysis now (optionally for one device) and returns the anomalies created or updated. */
        @PostMapping("/anomalies/analyze")
        @PreAuthorize(Roles.CAN_MANAGE)
        public List<Anomaly> analyze(@RequestBody(required = false) java.util.Map<String, String> body) {
            UUID deviceId = body == null || body.get("deviceId") == null ? null : UUID.fromString(body.get("deviceId"));
            List<UUID> ids;
            try {
                ids = anomalyService.analyze(deviceId);
            } catch (RuntimeException e) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Analysis failed", "The analyzer or device-service could not be reached.");
            }
            java.util.Set<UUID> set = new java.util.HashSet<>(ids);
            return service.anomalies(deviceId, null, null, Instant.now().minus(Duration.ofDays(1)), null).stream().filter(a -> set.contains(a.id())).toList();
        }

        @GetMapping(value = "/stream", produces = "text/event-stream")
        @PreAuthorize(Roles.CAN_READ)
        public SseEmitter stream() {
            return stream.subscribe();
        }
    }

    @RestController
    @RequestMapping("/internal/monitoring")
    public static class InternalController {
        private final MonitoringService service;
        private final MetricStore metrics;

        public InternalController(MonitoringService service, MetricStore metrics) {
            this.service = service;
            this.metrics = metrics;
        }

        @GetMapping("/summary")
        public List<DeviceMetricsSummary> summary() {
            return service.summary();
        }

        @DeleteMapping("/devices/{id}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void purge(@PathVariable UUID id) {
            metrics.purgeDevice(id);
        }
    }
}
