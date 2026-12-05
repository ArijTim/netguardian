package com.netguardian.monitoring.polling;

import com.netguardian.monitoring.polling.PollingPorts.AlertSignal;
import com.netguardian.monitoring.service.MonitoringService;
import com.netguardian.monitoring.web.Dtos.MonitoringRule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Threshold rules evaluated on every new sample. A rule fires only after the condition has held for
 * {@code sustainS} seconds, and clears (alert resolved) as soon as a sample is back within the threshold.
 * Breach state is kept in memory: after a restart a sustained condition simply re-qualifies.
 */
@Component
public class RuleEvaluator {

    /** What to do with the incident service after evaluating one sample. */
    public sealed interface Action permits Fire, Clear { }

    public record Fire(AlertSignal signal) implements Action { }

    public record Clear(String fingerprint) implements Action { }

    private record Breach(Instant since, boolean fired) { }

    private final MonitoringService monitoring;
    private final Clock clock;
    private final Map<String, Breach> breaches = new ConcurrentHashMap<>();
    private volatile List<MonitoringRule> cache = List.of();
    private volatile Instant cachedAt = Instant.EPOCH;

    public RuleEvaluator(MonitoringService monitoring, Clock clock) {
        this.monitoring = monitoring;
        this.clock = clock;
    }

    public static boolean breached(String comparator, double value, double threshold) {
        return switch (comparator) {
            case "GT" -> value > threshold;
            case "GTE" -> value >= threshold;
            case "LT" -> value < threshold;
            case "LTE" -> value <= threshold;
            default -> false;
        };
    }

    public static String fingerprint(UUID deviceId, UUID interfaceId, String metricKey, UUID ruleId) {
        return deviceId + "|" + (interfaceId == null ? "-" : interfaceId) + "|" + metricKey + "|rule:" + ruleId;
    }

    public List<Action> evaluate(UUID deviceId, String deviceName, String deviceType, String environment, UUID interfaceId, String ifName,
                                 String metricKey, double value, String dataSource) {
        Instant now = clock.instant();
        List<Action> actions = new ArrayList<>();
        for (MonitoringRule r : rules(now)) {
            if (!r.enabled() || !r.metricKey().equals(metricKey)) continue;
            if (r.deviceId() != null && !r.deviceId().equals(deviceId)) continue;
            if (r.deviceType() != null && !r.deviceType().equals(deviceType)) continue;
            String fp = fingerprint(deviceId, interfaceId, metricKey, r.id());
            if (breached(r.comparator(), value, r.threshold())) {
                Breach b = breaches.compute(fp, (k, old) -> old == null ? new Breach(now, false) : old);
                if (!b.fired() && Duration.between(b.since(), now).getSeconds() >= r.sustainS()) {
                    breaches.put(fp, new Breach(b.since(), true));
                    String where = deviceName + (ifName == null ? "" : " " + ifName);
                    String op = switch (r.comparator()) { case "GT" -> ">"; case "GTE" -> "≥"; case "LT" -> "<"; default -> "≤"; };
                    actions.add(new Fire(new AlertSignal(fp, "RULE", r.severity(), r.name() + " — " + where,
                            String.format(java.util.Locale.ROOT, "%s = %.2f (rule: %s %s %s%s)", metricKey, value, metricKey, op, trim(r.threshold()),
                                    r.sustainS() > 0 ? " for " + r.sustainS() + " s" : ""),
                            deviceId, deviceName, interfaceId, metricKey, value, r.threshold(), r.id(), null,
                            r.autoIncident() && !"LAB".equals(environment), dataSource)));
                }
            } else {
                Breach b = breaches.remove(fp);
                if (b != null && b.fired()) actions.add(new Clear(fp));
            }
        }
        return actions;
    }

    private List<MonitoringRule> rules(Instant now) {
        if (Duration.between(cachedAt, now).getSeconds() >= 30) {
            cache = monitoring.rules();
            cachedAt = now;
        }
        return cache;
    }

    /** Forces a reload on the next evaluation (rules edited). */
    public void invalidate() {
        cachedAt = Instant.EPOCH;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
