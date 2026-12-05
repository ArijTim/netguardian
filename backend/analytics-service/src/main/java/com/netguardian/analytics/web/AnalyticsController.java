package com.netguardian.analytics.web;

import com.netguardian.analytics.service.AnalyticsService;
import com.netguardian.analytics.service.AnalyticsService.Query;
import com.netguardian.common.security.Roles;
import com.netguardian.common.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Roles.CAN_READ)
public class AnalyticsController {

    private final AnalyticsService service;

    public AnalyticsController(AnalyticsService service) {
        this.service = service;
    }

    @ModelAttribute("q")
    Query query(@RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                @RequestParam(required = false) List<UUID> deviceIds, @RequestParam(required = false) String environment) {
        Instant t = to == null ? Instant.now() : to;
        Instant f = from == null ? t.minus(Duration.ofHours(24)) : from;
        if (!f.isBefore(t)) throw ApiException.badRequest("'from' must be before 'to'.", "from", "Must be before 'to'");
        if (Duration.between(f, t).compareTo(Duration.ofDays(400)) > 0) throw ApiException.badRequest("Range too long (max 400 days).", "from", "Max 400 days");
        if (deviceIds != null && deviceIds.size() > 50) throw ApiException.badRequest("At most 50 devices.", "deviceIds", "Max 50");
        if (environment != null && !List.of("PRODUCTION", "LAB").contains(environment)) throw ApiException.badRequest("Unknown environment.", "environment", "PRODUCTION or LAB");
        return new Query(f, t, deviceIds, environment);
    }

    @GetMapping("/analytics/availability")
    public List<AnalyticsService.AvailabilityRow> availability(@ModelAttribute("q") Query q) {
        return service.availability(q);
    }

    @GetMapping("/analytics/uptime-summary")
    public AnalyticsService.UptimeSummary uptime(@ModelAttribute("q") Query q) {
        return service.uptimeSummary(q);
    }

    @GetMapping("/analytics/bandwidth")
    public List<AnalyticsService.Series> bandwidth(@ModelAttribute("q") Query q) {
        return service.bandwidth(q, 5);
    }

    @GetMapping("/analytics/latency")
    public List<AnalyticsService.Series> latency(@ModelAttribute("q") Query q) {
        return service.deviceSeries(q, "icmp.rtt_avg_ms", 6);
    }

    @GetMapping("/analytics/packet-loss")
    public List<AnalyticsService.Series> packetLoss(@ModelAttribute("q") Query q) {
        return service.deviceSeries(q, "icmp.loss_pct", 6);
    }

    @GetMapping("/analytics/interface-utilization")
    public List<AnalyticsService.InterfaceUtilizationRow> interfaces(@ModelAttribute("q") Query q) {
        return service.interfaceUtilization(q);
    }

    @GetMapping("/analytics/device-comparison")
    public List<AnalyticsService.DeviceComparisonRow> comparison(@ModelAttribute("q") Query q) {
        return service.deviceComparison(q);
    }

    @GetMapping("/analytics/incidents")
    public AnalyticsService.IncidentAnalytics incidents(@ModelAttribute("q") Query q) {
        return service.incidents(q);
    }

    @GetMapping("/analytics/compare")
    public AnalyticsService.PeriodComparison compare(@RequestParam String metric,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) Instant to,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) Instant compareFrom,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) Instant compareTo,
                                                     @RequestParam(required = false) String environment) {
        if (!List.of("availability_pct", "icmp.rtt_avg_ms", "icmp.loss_pct", "cpu.util_pct", "mem.util_pct", "if.in_bps", "if.out_bps").contains(metric)) {
            throw ApiException.badRequest("Unsupported metric.", "metric", "Unsupported");
        }
        return service.compare(metric, from, to, compareFrom, compareTo, environment);
    }

    /** CSV exports. Cells are escaped and formula-leading characters neutralised (CSV injection). */
    @GetMapping(value = "/reports/{type}.csv", produces = "text/csv")
    public ResponseEntity<byte[]> report(@PathVariable String type, @ModelAttribute("q") Query q) {
        List<List<Object>> rows = new ArrayList<>();
        switch (type) {
            case "availability" -> {
                rows.add(List.of("device", "type", "availability_pct", "downtime_min", "outages", "avg_rtt_ms", "avg_loss_pct"));
                service.availability(q).forEach(r -> rows.add(java.util.Arrays.asList(r.deviceName(), r.type(), r.availabilityPct(), r.downtimeMinutes(),
                        r.outages(), r.avgRttMs(), r.avgLossPct())));
            }
            case "interfaces" -> {
                rows.add(List.of("device", "interface", "avg_util_pct", "p95_util_pct", "max_util_pct"));
                service.interfaceUtilization(q).forEach(r -> rows.add(List.of(r.deviceName(), r.name(), r.avgPct(), r.p95Pct(), r.maxPct())));
            }
            case "incidents" -> {
                rows.add(List.of("severity", "count"));
                var a = service.incidents(q);
                a.bySeverity().forEach((k, v) -> rows.add(List.of(k, v)));
                rows.add(List.of("mttr_minutes", a.mttrMinutes()));
                rows.add(List.of("mtta_minutes", a.mttaMinutes()));
            }
            case "latency", "packet-loss", "bandwidth" -> {
                rows.add(List.of("timestamp", "series", "metric", "unit", "value", "source"));
                List<AnalyticsService.Series> series = switch (type) {
                    case "latency" -> service.deviceSeries(q, "icmp.rtt_avg_ms", 50);
                    case "packet-loss" -> service.deviceSeries(q, "icmp.loss_pct", 50);
                    default -> service.bandwidth(q, 50);
                };
                series.forEach(s -> s.points().forEach(p -> rows.add(java.util.Arrays.asList(p.ts(), s.label(), s.metricKey(), s.unit(), p.value(), s.source()))));
            }
            default -> throw ApiException.notFound("Report type '" + type.replaceAll("[^a-z-]", "") + "'");
        }
        StringBuilder sb = new StringBuilder("# NetGuardian report ").append(type).append(' ').append(q.from()).append(" → ").append(q.to()).append('\n');
        rows.forEach(r -> sb.append(String.join(",", r.stream().map(AnalyticsController::cell).toList())).append('\n'));
        String filename = "netguardian-" + type + "-" + q.from().toString().substring(0, 10) + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String cell(Object v) {
        if (v == null) return "";
        String s = v.toString();
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 && !(v instanceof Number)) s = "'" + s; // neutralise spreadsheet formulas
        return s.matches(".*[\",\n\r].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
