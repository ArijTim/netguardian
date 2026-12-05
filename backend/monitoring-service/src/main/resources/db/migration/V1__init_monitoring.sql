-- NetGuardian — monitoring-service schema (schema: monitoring)
-- Configuration is kept apart from collected data:
--   configuration : monitoring_configuration, monitoring_rule
--   current state : device_monitoring_state, metric (latest value per series), snmp_counter_state
--   history       : monitoring_check, metric_history, metric_rollup, device_status_transition,
--                   interface_status_event, anomaly
-- device_id / interface_id reference inventory rows owned by device-service: no cross-schema FK
-- (each service owns its schema); consistency is kept through the internal API + delete events.

-- ---------------------------------------------------------------- configuration
CREATE TABLE monitoring_configuration (
    id                  UUID         PRIMARY KEY,
    device_id           UUID         NOT NULL UNIQUE,
    icmp_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    icmp_interval_s     INTEGER      NOT NULL DEFAULT 60   CHECK (icmp_interval_s BETWEEN 10 AND 3600),
    icmp_timeout_ms     INTEGER      NOT NULL DEFAULT 1000 CHECK (icmp_timeout_ms BETWEEN 100 AND 10000),
    icmp_packet_count   SMALLINT     NOT NULL DEFAULT 4    CHECK (icmp_packet_count BETWEEN 1 AND 20),
    snmp_enabled        BOOLEAN      NOT NULL DEFAULT FALSE,
    snmp_interval_s     INTEGER      NOT NULL DEFAULT 300  CHECK (snmp_interval_s BETWEEN 30 AND 3600),
    snmp_timeout_ms     INTEGER      NOT NULL DEFAULT 2000 CHECK (snmp_timeout_ms BETWEEN 200 AND 15000),
    snmp_retries        SMALLINT     NOT NULL DEFAULT 1    CHECK (snmp_retries BETWEEN 0 AND 5),
    -- Status state machine: N consecutive failures -> DOWN, M consecutive successes -> UP.
    failure_threshold   SMALLINT     NOT NULL DEFAULT 3    CHECK (failure_threshold BETWEEN 1 AND 20),
    recovery_threshold  SMALLINT     NOT NULL DEFAULT 2    CHECK (recovery_threshold BETWEEN 1 AND 20),
    latency_warning_ms  NUMERIC(10, 3) NOT NULL DEFAULT 150,
    loss_warning_pct    NUMERIC(5, 2)  NOT NULL DEFAULT 10 CHECK (loss_warning_pct BETWEEN 0 AND 100),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version             INTEGER      NOT NULL DEFAULT 0
);

-- Threshold rules that raise alerts (sent to incident-service).
CREATE TABLE monitoring_rule (
    id            UUID          PRIMARY KEY,
    name          VARCHAR(120)  NOT NULL UNIQUE,
    metric_key    VARCHAR(64)   NOT NULL,
    comparator    VARCHAR(3)    NOT NULL CHECK (comparator IN ('GT', 'GTE', 'LT', 'LTE')),
    threshold     DOUBLE PRECISION NOT NULL,
    sustain_s     INTEGER       NOT NULL DEFAULT 0 CHECK (sustain_s >= 0), -- must hold this long before firing
    severity      VARCHAR(8)    NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
    device_type   VARCHAR(16),  -- optional scope
    device_id     UUID,         -- optional scope
    auto_incident BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_rule_metric ON monitoring_rule (metric_key) WHERE enabled;

-- ---------------------------------------------------------------- current state
CREATE TABLE device_monitoring_state (
    device_id              UUID        PRIMARY KEY,
    status                 VARCHAR(8)  NOT NULL DEFAULT 'UNKNOWN' CHECK (status IN ('UP', 'DOWN', 'WARNING', 'UNKNOWN')),
    consecutive_failures   INTEGER     NOT NULL DEFAULT 0,
    consecutive_successes  INTEGER     NOT NULL DEFAULT 0,
    last_check_at          TIMESTAMPTZ,
    last_success_at        TIMESTAMPTZ,
    last_status_change_at  TIMESTAMPTZ,
    last_rtt_ms            NUMERIC(10, 3),
    last_loss_pct          NUMERIC(5, 2),
    next_icmp_due_at       TIMESTAMPTZ,
    next_snmp_due_at       TIMESTAMPTZ,
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_state_icmp_due ON device_monitoring_state (next_icmp_due_at);
CREATE INDEX ix_state_snmp_due ON device_monitoring_state (next_snmp_due_at);

-- One row per time series. History rows only carry (metric_id, ts, value): compact storage.
CREATE TABLE metric (
    id             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    device_id      UUID         NOT NULL,
    interface_id   UUID,                    -- NULL for device-level series
    metric_key     VARCHAR(64)  NOT NULL,   -- e.g. icmp.rtt_avg_ms, if.in_bps (catalog in docs/DATABASE.md)
    unit           VARCHAR(16)  NOT NULL,
    source         VARCHAR(10)  NOT NULL CHECK (source IN ('REAL', 'SIMULATED')),
    last_value     DOUBLE PRECISION,
    last_sample_at TIMESTAMPTZ,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ux_metric_series UNIQUE NULLS NOT DISTINCT (device_id, interface_id, metric_key, source)
);
CREATE INDEX ix_metric_device ON metric (device_id);

-- Last raw SNMP counter per interface/counter, needed to compute rates between polls.
CREATE TABLE snmp_counter_state (
    interface_id       UUID        NOT NULL,
    counter_key        VARCHAR(32) NOT NULL,   -- ifHCInOctets, ifInErrors, ...
    counter_bits       SMALLINT    NOT NULL CHECK (counter_bits IN (32, 64)),
    raw_value          NUMERIC(20, 0) NOT NULL, -- Counter64 exceeds BIGINT range
    sys_uptime_ticks   BIGINT      NOT NULL,    -- to detect agent restarts (discontinuities)
    discontinuity_time BIGINT,                  -- ifCounterDiscontinuityTime when supported
    sampled_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (interface_id, counter_key)
);

-- ---------------------------------------------------------------- history (partitioned)
CREATE TABLE monitoring_check (
    id              BIGINT       GENERATED ALWAYS AS IDENTITY,
    device_id       UUID         NOT NULL,
    check_type      VARCHAR(4)   NOT NULL CHECK (check_type IN ('ICMP', 'SNMP')),
    started_at      TIMESTAMPTZ  NOT NULL,
    duration_ms     INTEGER      NOT NULL,
    success         BOOLEAN      NOT NULL,
    packets_sent    SMALLINT,
    packets_received SMALLINT,
    packet_loss_pct NUMERIC(5, 2),
    rtt_min_ms      NUMERIC(10, 3),
    rtt_avg_ms      NUMERIC(10, 3),
    rtt_max_ms      NUMERIC(10, 3),
    error_code      VARCHAR(32),   -- TIMEOUT, UNREACHABLE, AUTH_FAILURE, NO_SUCH_OBJECT, ...
    error_message   VARCHAR(500),
    source          VARCHAR(10)  NOT NULL CHECK (source IN ('REAL', 'SIMULATED')),
    PRIMARY KEY (id, started_at)
) PARTITION BY RANGE (started_at);
CREATE INDEX ix_check_device_time ON monitoring_check (device_id, started_at DESC);

CREATE TABLE metric_history (
    metric_id BIGINT           NOT NULL REFERENCES metric (id) ON DELETE CASCADE,
    ts        TIMESTAMPTZ      NOT NULL,
    value     DOUBLE PRECISION NOT NULL,
    PRIMARY KEY (metric_id, ts)
) PARTITION BY RANGE (ts);

-- Downsampled history kept much longer than raw samples.
CREATE TABLE metric_rollup (
    metric_id    BIGINT           NOT NULL REFERENCES metric (id) ON DELETE CASCADE,
    resolution   VARCHAR(3)       NOT NULL CHECK (resolution IN ('5m', '1h')),
    bucket_start TIMESTAMPTZ      NOT NULL,
    min_value    DOUBLE PRECISION NOT NULL,
    max_value    DOUBLE PRECISION NOT NULL,
    avg_value    DOUBLE PRECISION NOT NULL,
    sample_count INTEGER          NOT NULL,
    PRIMARY KEY (metric_id, resolution, bucket_start)
);
CREATE INDEX ix_rollup_time ON metric_rollup (resolution, bucket_start);

CREATE TABLE device_status_transition (
    id          BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    device_id   UUID        NOT NULL,
    from_status VARCHAR(8)  NOT NULL,
    to_status   VARCHAR(8)  NOT NULL,
    reason      VARCHAR(255) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_transition_device_time ON device_status_transition (device_id, occurred_at DESC);
CREATE INDEX ix_transition_time        ON device_status_transition (occurred_at DESC);

CREATE TABLE interface_status_event (
    id           BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    device_id    UUID        NOT NULL,
    interface_id UUID        NOT NULL,
    admin_status VARCHAR(8)  NOT NULL,
    oper_status  VARCHAR(16) NOT NULL,
    occurred_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_if_event_interface_time ON interface_status_event (interface_id, occurred_at DESC);

-- ---------------------------------------------------------------- anomalies
-- A statistical anomaly is NOT an incident. It may raise an alert; an operator (or an
-- auto-incident rule) turns alerts into incidents in incident-service.
CREATE TABLE anomaly (
    id                UUID          PRIMARY KEY,
    device_id         UUID          NOT NULL,
    interface_id      UUID,
    metric_key        VARCHAR(64)   NOT NULL,
    method            VARCHAR(20)   NOT NULL CHECK (method IN ('ISOLATION_FOREST', 'ZSCORE', 'EWMA', 'THRESHOLD', 'AVAILABILITY_CHANGE')),
    observed_value    DOUBLE PRECISION NOT NULL,
    baseline_value    DOUBLE PRECISION,
    expected_low      DOUBLE PRECISION,
    expected_high     DOUBLE PRECISION,
    score             DOUBLE PRECISION,         -- method-specific, normalized to [0,1] when possible
    severity          VARCHAR(8)    NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
    explanation       TEXT          NOT NULL,
    fingerprint       VARCHAR(128)  NOT NULL,  -- device|interface|metric|direction
    status            VARCHAR(8)    NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CLEARED')),
    first_detected_at TIMESTAMPTZ   NOT NULL,
    last_detected_at  TIMESTAMPTZ   NOT NULL,
    occurrence_count  INTEGER       NOT NULL DEFAULT 1,
    cleared_at        TIMESTAMPTZ,
    alert_id          UUID,                    -- alert raised in incident-service, if any
    source            VARCHAR(10)   NOT NULL CHECK (source IN ('REAL', 'SIMULATED'))
);
-- De-duplication: at most one ACTIVE anomaly per fingerprint (ongoing anomaly is updated, not re-created).
CREATE UNIQUE INDEX ux_anomaly_active_fingerprint ON anomaly (fingerprint) WHERE status = 'ACTIVE';
CREATE INDEX ix_anomaly_device_time ON anomaly (device_id, last_detected_at DESC);

CREATE TABLE audit_event (
    id             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    actor_id       UUID,
    actor_username VARCHAR(50),
    action         VARCHAR(64)  NOT NULL,
    resource_type  VARCHAR(64)  NOT NULL,
    resource_id    VARCHAR(64),
    client_ip      INET,
    details        JSONB        NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX ix_audit_event_time ON audit_event (occurred_at DESC);
