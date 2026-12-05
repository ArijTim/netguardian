-- NetGuardian — incident-service schema (schema: incident)
-- Alert  = a signal (rule breach, status change, anomaly). De-duplicated by fingerprint.
-- Incident = a managed work item with a lifecycle, owner and timeline. May group several alerts.

CREATE TABLE incident (
    id                  UUID         PRIMARY KEY,
    number              BIGINT       GENERATED ALWAYS AS IDENTITY UNIQUE, -- shown as INC-000042
    title               VARCHAR(200) NOT NULL,
    description         TEXT,
    severity            VARCHAR(8)   NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
    status              VARCHAR(12)  NOT NULL DEFAULT 'OPEN'
                            CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'IN_PROGRESS', 'RESOLVED', 'CLOSED')),
    origin              VARCHAR(10)  NOT NULL CHECK (origin IN ('AUTOMATIC', 'MANUAL')),
    device_id           UUID,                 -- inventory device (no cross-schema FK)
    device_name         VARCHAR(128),         -- snapshot for display/history
    assignee_id         UUID,
    assignee_username   VARCHAR(50),
    created_by_id       UUID,                 -- NULL when created by the system
    created_by_username VARCHAR(50),
    resolution_note     TEXT,
    opened_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    acknowledged_at     TIMESTAMPTZ,
    resolved_at         TIMESTAMPTZ,
    closed_at           TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version             INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT ck_incident_resolved CHECK (status NOT IN ('RESOLVED', 'CLOSED') OR resolved_at IS NOT NULL),
    CONSTRAINT ck_incident_closed   CHECK (status <> 'CLOSED' OR closed_at IS NOT NULL)
);
CREATE INDEX ix_incident_status_sev ON incident (status, severity);
CREATE INDEX ix_incident_device     ON incident (device_id, opened_at DESC);
CREATE INDEX ix_incident_assignee   ON incident (assignee_id) WHERE status NOT IN ('RESOLVED', 'CLOSED');
CREATE INDEX ix_incident_opened     ON incident (opened_at DESC);

CREATE TABLE alert (
    id               UUID          PRIMARY KEY,
    fingerprint      VARCHAR(128)  NOT NULL,
    source           VARCHAR(10)   NOT NULL CHECK (source IN ('RULE', 'STATUS', 'ANOMALY', 'MANUAL')),
    severity         VARCHAR(8)    NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'HIGH', 'CRITICAL')),
    status           VARCHAR(12)   NOT NULL DEFAULT 'FIRING' CHECK (status IN ('FIRING', 'ACKNOWLEDGED', 'RESOLVED')),
    title            VARCHAR(200)  NOT NULL,
    message          TEXT,
    device_id        UUID,
    device_name      VARCHAR(128),
    interface_id     UUID,
    metric_key       VARCHAR(64),
    observed_value   DOUBLE PRECISION,
    threshold_value  DOUBLE PRECISION,
    rule_id          UUID,
    anomaly_id       UUID,
    data_source      VARCHAR(10)   NOT NULL DEFAULT 'REAL' CHECK (data_source IN ('REAL', 'SIMULATED')),
    first_seen_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    last_seen_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    occurrence_count INTEGER       NOT NULL DEFAULT 1,
    acknowledged_by  VARCHAR(50),
    acknowledged_at  TIMESTAMPTZ,
    resolved_at      TIMESTAMPTZ,
    incident_id      UUID          REFERENCES incident (id) ON DELETE SET NULL
);
-- De-duplication: a repeated signal updates the open alert (last_seen_at, occurrence_count).
CREATE UNIQUE INDEX ux_alert_open_fingerprint ON alert (fingerprint) WHERE status <> 'RESOLVED';
CREATE INDEX ix_alert_status_sev ON alert (status, severity);
CREATE INDEX ix_alert_device     ON alert (device_id, last_seen_at DESC);
CREATE INDEX ix_alert_incident   ON alert (incident_id);

CREATE TABLE incident_comment (
    id              UUID        PRIMARY KEY,
    incident_id     UUID        NOT NULL REFERENCES incident (id) ON DELETE CASCADE,
    author_id       UUID        NOT NULL,
    author_username VARCHAR(50) NOT NULL,
    body            TEXT        NOT NULL CHECK (length(body) BETWEEN 1 AND 5000),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    edited_at       TIMESTAMPTZ
);
CREATE INDEX ix_comment_incident ON incident_comment (incident_id, created_at);

-- Append-only timeline backing the incident detail page.
CREATE TABLE incident_event (
    id             BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    incident_id    UUID        NOT NULL REFERENCES incident (id) ON DELETE CASCADE,
    event_type     VARCHAR(20) NOT NULL CHECK (event_type IN
                       ('CREATED', 'STATUS_CHANGED', 'SEVERITY_CHANGED', 'ASSIGNED', 'UNASSIGNED',
                        'COMMENTED', 'ALERT_LINKED', 'ALERT_RESOLVED')),
    actor_id       UUID,
    actor_username VARCHAR(50),               -- 'system' for automatic events
    from_value     VARCHAR(64),
    to_value       VARCHAR(64),
    details        JSONB       NOT NULL DEFAULT '{}'::jsonb,
    occurred_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_event_incident ON incident_event (incident_id, occurred_at);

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
