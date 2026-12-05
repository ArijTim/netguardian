package com.netguardian.monitoring.polling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Storage housekeeping (hourly + at startup): creates daily partitions ahead, computes 5-minute and 1-hour rollups
 * idempotently (UPSERT over a sliding window), then enforces retention by dropping whole partitions.
 */
@Component
public class MaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceJob.class);
    private final JdbcTemplate jdbc;
    private final int rawDays, checksDays, rollup5mDays, rollup1hDays;

    public MaintenanceJob(JdbcTemplate jdbc,
                          @Value("${netguardian.retention.raw-days:7}") int rawDays,
                          @Value("${netguardian.retention.checks-days:30}") int checksDays,
                          @Value("${netguardian.retention.rollup-5m-days:90}") int rollup5mDays,
                          @Value("${netguardian.retention.rollup-1h-days:730}") int rollup1hDays) {
        this.jdbc = jdbc;
        this.rawDays = Math.max(1, rawDays);
        this.checksDays = Math.max(1, checksDays);
        this.rollup5mDays = Math.max(1, rollup5mDays);
        this.rollup1hDays = Math.max(1, rollup1hDays);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        run();
    }

    @Scheduled(cron = "${netguardian.retention.cron:0 7 * * * *}")
    public void run() {
        try {
            int created = jdbc.queryForObject("SELECT ensure_daily_partitions('metric_history', 3) + ensure_daily_partitions('monitoring_check', 3)", Integer.class);
            int r5 = rollup5m();
            int r1 = rollup1h();
            int dropped = jdbc.queryForObject("SELECT drop_partitions_before('metric_history', now() - make_interval(days => ?)) "
                    + "+ drop_partitions_before('monitoring_check', now() - make_interval(days => ?))", Integer.class, rawDays, checksDays);
            int expired = jdbc.update("DELETE FROM metric_rollup WHERE (resolution = '5m' AND bucket_start < now() - make_interval(days => ?)) "
                    + "OR (resolution = '1h' AND bucket_start < now() - make_interval(days => ?))", rollup5mDays, rollup1hDays);
            log.info("maintenance: {} partitions created, {} 5m + {} 1h rollups upserted, {} partitions dropped, {} rollups expired",
                    created, r5, r1, dropped, expired);
        } catch (RuntimeException e) {
            log.error("maintenance failed: {}", e.getMessage());
        }
    }

    /** 5-minute buckets from raw samples, last 3 hours, only buckets that are complete. */
    int rollup5m() {
        return jdbc.update("""
                INSERT INTO metric_rollup (metric_id, resolution, bucket_start, min_value, max_value, avg_value, sample_count)
                SELECT metric_id, '5m', date_bin('5 minutes', ts, TIMESTAMPTZ '2000-01-01') AS b, min(value), max(value), avg(value), count(*)
                FROM metric_history
                WHERE ts >= date_bin('5 minutes', now() - interval '3 hours', TIMESTAMPTZ '2000-01-01')
                  AND ts < date_bin('5 minutes', now(), TIMESTAMPTZ '2000-01-01')
                GROUP BY metric_id, b
                ON CONFLICT (metric_id, resolution, bucket_start) DO UPDATE SET min_value = EXCLUDED.min_value, max_value = EXCLUDED.max_value,
                  avg_value = EXCLUDED.avg_value, sample_count = EXCLUDED.sample_count""");
    }

    /** 1-hour buckets from the 5-minute rollups (sample-weighted mean), last 26 hours. */
    int rollup1h() {
        return jdbc.update("""
                INSERT INTO metric_rollup (metric_id, resolution, bucket_start, min_value, max_value, avg_value, sample_count)
                SELECT metric_id, '1h', date_trunc('hour', bucket_start) AS b, min(min_value), max(max_value),
                       sum(avg_value * sample_count) / sum(sample_count), sum(sample_count)
                FROM metric_rollup
                WHERE resolution = '5m' AND bucket_start >= date_trunc('hour', now() - interval '26 hours') AND bucket_start < date_trunc('hour', now())
                GROUP BY metric_id, b
                ON CONFLICT (metric_id, resolution, bucket_start) DO UPDATE SET min_value = EXCLUDED.min_value, max_value = EXCLUDED.max_value,
                  avg_value = EXCLUDED.avg_value, sample_count = EXCLUDED.sample_count""");
    }
}
