package com.netguardian.monitoring.polling;

import static org.assertj.core.api.Assertions.assertThat;

import com.netguardian.monitoring.polling.CounterRate.Sample;
import com.netguardian.monitoring.polling.StatusEvaluator.State;
import com.netguardian.monitoring.polling.StatusEvaluator.Thresholds;
import java.math.BigInteger;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class PollingLogicTest {

    static final Thresholds T = new Thresholds(3, 2, 150, 5);
    static final Instant T0 = Instant.parse("2026-12-02T10:00:00Z");

    // ------------------------------------------------------------------ status state machine
    @Test
    void oneFailedProbeNeverMarksDown() {
        var o = StatusEvaluator.evaluate(new State("UP", 0, 10), false, null, 100.0, T);
        assertThat(o.next().status()).isEqualTo("UP");
        assertThat(o.changed()).isFalse();
        assertThat(o.next().consecutiveFailures()).isEqualTo(1);
    }

    @Test
    void downAfterThresholdThenRecoveryNeedsConsecutiveSuccesses() {
        State s = new State("UP", 0, 10);
        s = StatusEvaluator.evaluate(s, false, null, 100.0, T).next();
        s = StatusEvaluator.evaluate(s, false, null, 100.0, T).next();
        var down = StatusEvaluator.evaluate(s, false, null, 100.0, T);
        assertThat(down.next().status()).isEqualTo("DOWN");
        assertThat(down.reason()).isEqualTo("3 consecutive ICMP checks failed");

        var first = StatusEvaluator.evaluate(down.next(), true, 1.0, 0.0, T);
        assertThat(first.next().status()).isEqualTo("DOWN"); // 1 success < recovery threshold 2
        assertThat(first.changed()).isFalse();
        var second = StatusEvaluator.evaluate(first.next(), true, 1.0, 0.0, T);
        assertThat(second.next().status()).isEqualTo("UP");
        assertThat(second.reason()).isEqualTo("2 consecutive successful checks");
    }

    @Test
    void flappingDoesNotReachDown() {
        State s = new State("UP", 0, 5);
        for (int i = 0; i < 10; i++) {
            s = StatusEvaluator.evaluate(s, i % 2 == 0, 1.0, 0.0, T).next();
            assertThat(s.status()).isEqualTo("UP");
        }
    }

    @Test
    void warningOnLatencyOrLossAndBack() {
        var slow = StatusEvaluator.evaluate(new State("UP", 0, 3), true, 180.0, 0.0, T);
        assertThat(slow.next().status()).isEqualTo("WARNING");
        assertThat(slow.reason()).contains("Latency 180.0 ms");
        var lossy = StatusEvaluator.evaluate(new State("UP", 0, 3), true, 2.0, 25.0, T);
        assertThat(lossy.reason()).contains("Packet loss 25%");
        var back = StatusEvaluator.evaluate(slow.next(), true, 3.0, 0.0, T);
        assertThat(back.next().status()).isEqualTo("UP");
        assertThat(back.reason()).isEqualTo("Back within thresholds");
    }

    @Test
    void unknownBecomesUpOnFirstSuccessAndDownOnlyAfterThreshold() {
        assertThat(StatusEvaluator.evaluate(State.initial(), true, 1.0, 0.0, T).next().status()).isEqualTo("UP");
        State s = State.initial();
        s = StatusEvaluator.evaluate(s, false, null, null, T).next();
        assertThat(s.status()).isEqualTo("UNKNOWN");
        s = StatusEvaluator.evaluate(s, false, null, null, T).next();
        assertThat(StatusEvaluator.evaluate(s, false, null, null, T).next().status()).isEqualTo("DOWN");
    }

    // ------------------------------------------------------------------ counters
    static Sample s(long raw, int bits, long ticks, Long disc, int seconds) {
        return new Sample(BigInteger.valueOf(raw), bits, ticks, disc, T0.plusSeconds(seconds));
    }

    @Test
    void rateUsesAgentUptime() {
        // 300 s by sysUpTime even though the collector observed 302 s
        assertThat(CounterRate.perSecond(s(1_000, 64, 10_000, null, 0), s(31_000, 64, 40_000, null, 302)).getAsDouble()).isEqualTo(100.0);
    }

    @Test
    void counter32WrapIsCorrected() {
        long prev = 4_294_967_000L; // 296 below 2^32
        var rate = CounterRate.perSecond(s(prev, 32, 0, null, 0), s(704, 32, 1_000, null, 10));
        assertThat(rate.getAsDouble()).isEqualTo(100.0); // (296 + 704) / 10 s
    }

    @Test
    void counter64DecreaseIsAResetNotAWrap() {
        assertThat(CounterRate.perSecond(s(5_000, 64, 0, null, 0), s(10, 64, 1_000, null, 10))).isEmpty();
    }

    @Test
    void discontinuitiesDiscardTheSample() {
        assertThat(CounterRate.perSecond(s(5_000, 32, 50_000, null, 0), s(6_000, 32, 100, null, 300))).isEmpty(); // reboot
        assertThat(CounterRate.perSecond(s(5_000, 64, 0, 10L, 0), s(6_000, 64, 1_000, 99L, 10))).isEmpty();      // ifCounterDiscontinuityTime
        assertThat(CounterRate.perSecond(s(5_000, 32, 0, null, 0), s(6_000, 64, 1_000, null, 10))).isEmpty();      // width changed
        assertThat(CounterRate.perSecond(null, s(6_000, 64, 1_000, null, 10))).isEmpty();                           // first sample
        assertThat(CounterRate.perSecond(s(5_000, 64, 0, null, 0), s(6_000, 64, 1_000, null, 7200))).isEmpty();      // stale baseline
    }

    @Test
    void counter64BeyondLongRange() {
        BigInteger big = BigInteger.ONE.shiftLeft(63).add(BigInteger.TEN); // > Long.MAX_VALUE
        var prev = new Sample(big, 64, 0, null, T0);
        var cur = new Sample(big.add(BigInteger.valueOf(1_250_000_000)), 64, 1_000, null, T0.plusSeconds(10));
        assertThat(CounterRate.perSecond(prev, cur).getAsDouble()).isEqualTo(125_000_000.0);
    }

    @Test
    void utilization() {
        assertThat(CounterRate.utilizationPct(250_000_000, 1_000_000_000L).getAsDouble()).isEqualTo(25.0);
        assertThat(CounterRate.utilizationPct(2e9, 1_000_000_000L).getAsDouble()).isEqualTo(100.0);
        assertThat(CounterRate.utilizationPct(1e6, null)).isEmpty();
    }
}
