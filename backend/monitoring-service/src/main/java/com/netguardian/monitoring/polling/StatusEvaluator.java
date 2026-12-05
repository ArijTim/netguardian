package com.netguardian.monitoring.polling;

/**
 * Device status state machine (pure, unit-tested).
 * <ul>
 *   <li>DOWN only after {@code failureThreshold} consecutive failed ICMP checks — one lost probe never flips a device.</li>
 *   <li>Leaving DOWN requires {@code recoveryThreshold} consecutive successful checks.</li>
 *   <li>WARNING = reachable but latency above / loss above the configured thresholds.</li>
 *   <li>UNKNOWN = never checked yet (stays UNKNOWN until the first success or a confirmed failure).</li>
 * </ul>
 */
public final class StatusEvaluator {

    public record State(String status, int consecutiveFailures, int consecutiveSuccesses) {
        public static State initial() {
            return new State("UNKNOWN", 0, 0);
        }
    }

    public record Thresholds(int failureThreshold, int recoveryThreshold, double latencyWarningMs, double lossWarningPct) { }

    /** {@code reason} is non-null only when the status changed. */
    public record Outcome(State next, String reason) {
        public boolean changed() {
            return reason != null;
        }
    }

    private StatusEvaluator() {
    }

    public static Outcome evaluate(State prev, boolean reachable, Double rttMs, Double lossPct, Thresholds t) {
        if (!reachable) {
            int fails = prev.consecutiveFailures() + 1;
            if (!"DOWN".equals(prev.status()) && fails >= t.failureThreshold()) {
                return new Outcome(new State("DOWN", fails, 0), fails + " consecutive ICMP checks failed");
            }
            return new Outcome(new State(prev.status(), fails, 0), null);
        }
        int ok = prev.consecutiveSuccesses() + 1;
        boolean degraded = (rttMs != null && rttMs > t.latencyWarningMs()) || (lossPct != null && lossPct > t.lossWarningPct());
        String target = degraded ? "WARNING" : "UP";
        if ("DOWN".equals(prev.status()) && ok < t.recoveryThreshold()) {
            return new Outcome(new State("DOWN", 0, ok), null); // recovering, not yet confirmed
        }
        if (target.equals(prev.status())) {
            return new Outcome(new State(target, 0, ok), null);
        }
        String reason = switch (prev.status()) {
            case "DOWN" -> ok + " consecutive successful checks";
            case "UNKNOWN" -> degraded ? "First check: " + degradedReason(rttMs, lossPct, t) : "First successful check";
            default -> degraded ? degradedReason(rttMs, lossPct, t) : "Back within thresholds";
        };
        return new Outcome(new State(target, 0, ok), reason);
    }

    static String degradedReason(Double rtt, Double loss, Thresholds t) {
        if (loss != null && loss > t.lossWarningPct()) return String.format(java.util.Locale.ROOT, "Packet loss %.0f%% above %.0f%%", loss, t.lossWarningPct());
        return String.format(java.util.Locale.ROOT, "Latency %.1f ms above %.0f ms", rtt, t.latencyWarningMs());
    }
}
