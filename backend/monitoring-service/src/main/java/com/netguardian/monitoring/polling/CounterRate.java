package com.netguardian.monitoring.polling;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalDouble;

/**
 * Rate of an SNMP counter between two polls (pure, unit-tested).
 * <ul>
 *   <li>Elapsed time comes from the agent's sysUpTime when it advanced (immune to collector jitter), else wall clock.</li>
 *   <li>Counter32 wrapping is corrected once (+2^32). A decrease of a Counter64 cannot be a wrap → reset.</li>
 *   <li>Discontinuities (agent restart = sysUpTime went back, ifCounterDiscontinuityTime changed, counter width changed)
 *       discard the sample: no rate is reported rather than a wrong one.</li>
 * </ul>
 */
public final class CounterRate {

    public record Sample(BigInteger raw, int bits, long sysUpTimeTicks, Long discontinuityTime, Instant at) { }

    private static final BigInteger TWO_32 = BigInteger.ONE.shiftLeft(32);
    /** Guard: a 32-bit counter cannot meaningfully wrap more than once between polls longer than this. */
    private static final Duration MAX_ELAPSED = Duration.ofHours(1);

    private CounterRate() {
    }

    public static OptionalDouble perSecond(Sample prev, Sample cur) {
        if (prev == null || cur == null || prev.bits() != cur.bits()) return OptionalDouble.empty();
        if (cur.sysUpTimeTicks() < prev.sysUpTimeTicks()) return OptionalDouble.empty(); // agent restarted
        if (prev.discontinuityTime() != null && cur.discontinuityTime() != null && !prev.discontinuityTime().equals(cur.discontinuityTime())) {
            return OptionalDouble.empty();
        }
        double seconds = (cur.sysUpTimeTicks() - prev.sysUpTimeTicks()) / 100.0; // TimeTicks = 1/100 s
        if (seconds <= 0) seconds = Duration.between(prev.at(), cur.at()).toMillis() / 1000.0;
        if (seconds <= 0 || Duration.between(prev.at(), cur.at()).compareTo(MAX_ELAPSED) > 0) return OptionalDouble.empty();

        BigInteger delta = cur.raw().subtract(prev.raw());
        if (delta.signum() < 0) {
            if (cur.bits() != 32) return OptionalDouble.empty(); // Counter64 went back: reset, not a wrap
            delta = delta.add(TWO_32);
        }
        return OptionalDouble.of(new BigDecimal(delta).divide(BigDecimal.valueOf(seconds), MathContext.DECIMAL64).doubleValue());
    }

    /** Utilization in percent of the interface speed; empty when the speed is unknown. */
    public static OptionalDouble utilizationPct(double bitsPerSecond, Long speedBps) {
        if (speedBps == null || speedBps <= 0) return OptionalDouble.empty();
        return OptionalDouble.of(Math.min(100.0, bitsPerSecond * 100.0 / speedBps));
    }
}
