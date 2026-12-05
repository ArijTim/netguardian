-- NetGuardian — partition maintenance for high-volume history tables.
-- Daily range partitions. monitoring-service calls these functions from a scheduled job:
--   SELECT monitoring.ensure_daily_partitions('monitoring_check', 3);
--   SELECT monitoring.drop_partitions_before('metric_history', now() - interval '7 days');
-- Retention defaults (configurable via env, see docs/DATABASE.md):
--   metric_history raw 7d | metric_rollup 5m 90d, 1h 730d | monitoring_check 30d

CREATE OR REPLACE FUNCTION ensure_daily_partitions(parent_table TEXT, days_ahead INTEGER)
RETURNS INTEGER
LANGUAGE plpgsql AS $$
DECLARE
    d         DATE;
    part_name TEXT;
    created   INTEGER := 0;
BEGIN
    IF parent_table NOT IN ('monitoring_check', 'metric_history') THEN
        RAISE EXCEPTION 'unsupported partitioned table: %', parent_table;
    END IF;
    FOR d IN SELECT generate_series(current_date - 1, current_date + days_ahead, interval '1 day')::date LOOP
        part_name := format('%s_p%s', parent_table, to_char(d, 'YYYYMMDD'));
        IF to_regclass(format('%I.%I', current_schema(), part_name)) IS NULL THEN
            EXECUTE format('CREATE TABLE %I PARTITION OF %I FOR VALUES FROM (%L) TO (%L)',
                           part_name, parent_table, d::timestamptz, (d + 1)::timestamptz);
            created := created + 1;
        END IF;
    END LOOP;
    RETURN created;
END;
$$;

CREATE OR REPLACE FUNCTION drop_partitions_before(parent_table TEXT, cutoff TIMESTAMPTZ)
RETURNS INTEGER
LANGUAGE plpgsql AS $$
DECLARE
    part    RECORD;
    dropped INTEGER := 0;
BEGIN
    IF parent_table NOT IN ('monitoring_check', 'metric_history') THEN
        RAISE EXCEPTION 'unsupported partitioned table: %', parent_table;
    END IF;
    FOR part IN
        SELECT c.relname
        FROM pg_inherits i
        JOIN pg_class c ON c.oid = i.inhrelid
        JOIN pg_class p ON p.oid = i.inhparent
        JOIN pg_namespace n ON n.oid = p.relnamespace
        WHERE p.relname = parent_table AND n.nspname = current_schema()
          AND c.relname ~ '_p[0-9]{8}$'
    LOOP
        -- Partition covers [day, day+1): drop only when its whole range is older than the cutoff.
        IF (to_date(right(part.relname, 8), 'YYYYMMDD') + 1)::timestamptz <= cutoff THEN
            EXECUTE format('DROP TABLE %I', part.relname);
            dropped := dropped + 1;
        END IF;
    END LOOP;
    RETURN dropped;
END;
$$;

-- Catch-all so an insert never fails if the maintenance job is late; rows landing here are
-- reported by the service health indicator.
CREATE TABLE monitoring_check_default PARTITION OF monitoring_check DEFAULT;
CREATE TABLE metric_history_default   PARTITION OF metric_history   DEFAULT;

SELECT ensure_daily_partitions('monitoring_check', 3);
SELECT ensure_daily_partitions('metric_history', 3);
