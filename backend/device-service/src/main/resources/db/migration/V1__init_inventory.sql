-- NetGuardian — device-service schema (schema: inventory)
-- Owns the device inventory, interfaces, documented topology links, SNMP credentials
-- (encrypted at rest) and authorized network discovery.

-- ---------------------------------------------------------------- locations
CREATE TABLE site (
    id          UUID         PRIMARY KEY,
    name        VARCHAR(100) NOT NULL UNIQUE,
    address     VARCHAR(255),
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE network_segment (
    id          UUID         PRIMARY KEY,
    site_id     UUID         REFERENCES site (id) ON DELETE SET NULL,
    name        VARCHAR(100) NOT NULL UNIQUE,
    cidr        CIDR         NOT NULL,
    vlan_id     SMALLINT     CHECK (vlan_id BETWEEN 1 AND 4094),
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_segment_site ON network_segment (site_id);

-- ---------------------------------------------------------------- credentials
-- Secret columns hold AES-256-GCM ciphertext (12-byte IV || ciphertext || tag).
-- key_version allows key rotation. These columns are NEVER serialized by the REST API.
CREATE TABLE device_credential (
    id              UUID         PRIMARY KEY,
    name            VARCHAR(100) NOT NULL UNIQUE,
    snmp_version    VARCHAR(4)   NOT NULL CHECK (snmp_version IN ('V2C', 'V3')),
    port            INTEGER      NOT NULL DEFAULT 161 CHECK (port BETWEEN 1 AND 65535),
    community_enc   BYTEA,                                  -- v2c
    v3_username     VARCHAR(64),                            -- v3 (not secret)
    security_level  VARCHAR(16)  CHECK (security_level IN ('NO_AUTH_NO_PRIV', 'AUTH_NO_PRIV', 'AUTH_PRIV')),
    auth_protocol   VARCHAR(8)   CHECK (auth_protocol IN ('MD5', 'SHA', 'SHA224', 'SHA256', 'SHA384', 'SHA512')),
    auth_key_enc    BYTEA,
    priv_protocol   VARCHAR(8)   CHECK (priv_protocol IN ('DES', 'AES128', 'AES192', 'AES256')),
    priv_key_enc    BYTEA,
    key_version     SMALLINT     NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_cred_v2c CHECK (snmp_version <> 'V2C' OR community_enc IS NOT NULL),
    CONSTRAINT ck_cred_v3  CHECK (snmp_version <> 'V3'  OR (v3_username IS NOT NULL AND security_level IS NOT NULL)),
    CONSTRAINT ck_cred_v3_auth CHECK (security_level IS DISTINCT FROM 'AUTH_NO_PRIV'
                                      OR (auth_protocol IS NOT NULL AND auth_key_enc IS NOT NULL)),
    CONSTRAINT ck_cred_v3_priv CHECK (security_level IS DISTINCT FROM 'AUTH_PRIV'
                                      OR (auth_protocol IS NOT NULL AND auth_key_enc IS NOT NULL
                                          AND priv_protocol IS NOT NULL AND priv_key_enc IS NOT NULL))
);

-- ---------------------------------------------------------------- devices
CREATE TABLE network_device (
    id                    UUID         PRIMARY KEY,
    name                  VARCHAR(128) NOT NULL,
    ip_address            INET         NOT NULL,
    mac_address           MACADDR,
    device_type           VARCHAR(16)  NOT NULL CHECK (device_type IN
                              ('ROUTER', 'SWITCH', 'FIREWALL', 'SERVER', 'ACCESS_POINT', 'LINUX_HOST', 'VIRTUAL_MACHINE')),
    manufacturer          VARCHAR(100),
    model                 VARCHAR(100),
    operating_system      VARCHAR(150),
    site_id               UUID         REFERENCES site (id) ON DELETE SET NULL,
    segment_id            UUID         REFERENCES network_segment (id) ON DELETE SET NULL,
    description           TEXT,
    credential_id         UUID         REFERENCES device_credential (id) ON DELETE SET NULL,
    environment           VARCHAR(16)  NOT NULL DEFAULT 'PRODUCTION' CHECK (environment IN ('PRODUCTION', 'LAB')),
    monitoring_enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    -- Denormalized from monitoring-service (pushed via internal API) for inventory listing/filtering.
    monitoring_status     VARCHAR(8)   NOT NULL DEFAULT 'UNKNOWN' CHECK (monitoring_status IN ('UP', 'DOWN', 'WARNING', 'UNKNOWN')),
    last_successful_check TIMESTAMPTZ,
    last_status_change    TIMESTAMPTZ,
    -- SNMP system group (refreshed by polling)
    sys_name              VARCHAR(255),
    sys_descr             TEXT,
    sys_object_id         VARCHAR(128),
    sys_uptime_seconds    BIGINT,
    created_by            UUID,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version               INTEGER      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_device_name ON network_device (lower(name));
CREATE UNIQUE INDEX ux_device_ip   ON network_device (ip_address);
CREATE INDEX ix_device_type        ON network_device (device_type);
CREATE INDEX ix_device_status      ON network_device (monitoring_status);
CREATE INDEX ix_device_site        ON network_device (site_id);
CREATE INDEX ix_device_segment     ON network_device (segment_id);
CREATE INDEX ix_device_name_prefix ON network_device (lower(name) text_pattern_ops);

CREATE TABLE device_interface (
    id            UUID         PRIMARY KEY,
    device_id     UUID         NOT NULL REFERENCES network_device (id) ON DELETE CASCADE,
    if_index      INTEGER      NOT NULL CHECK (if_index > 0),
    name          VARCHAR(128) NOT NULL,      -- ifName
    description   VARCHAR(255),               -- ifDescr
    alias         VARCHAR(255),               -- ifAlias
    if_type       INTEGER,                    -- IANAifType
    speed_bps     BIGINT       CHECK (speed_bps >= 0),  -- ifHighSpeed*1e6 or ifSpeed
    mac_address   MACADDR,
    mtu           INTEGER,
    admin_status  VARCHAR(8)   NOT NULL DEFAULT 'UNKNOWN' CHECK (admin_status IN ('UP', 'DOWN', 'TESTING', 'UNKNOWN')),
    oper_status   VARCHAR(16)  NOT NULL DEFAULT 'UNKNOWN' CHECK (oper_status IN
                      ('UP', 'DOWN', 'TESTING', 'UNKNOWN', 'DORMANT', 'NOT_PRESENT', 'LOWER_LAYER_DOWN')),
    monitored     BOOLEAN      NOT NULL DEFAULT TRUE,
    last_change   TIMESTAMPTZ,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ux_interface_device_ifindex UNIQUE (device_id, if_index)
);

-- Documented (stored) topology relationships. Never inferred from IP addresses.
CREATE TABLE network_link (
    id                  UUID        PRIMARY KEY,
    source_device_id    UUID        NOT NULL REFERENCES network_device (id) ON DELETE CASCADE,
    source_interface_id UUID        REFERENCES device_interface (id) ON DELETE SET NULL,
    target_device_id    UUID        NOT NULL REFERENCES network_device (id) ON DELETE CASCADE,
    target_interface_id UUID        REFERENCES device_interface (id) ON DELETE SET NULL,
    link_type           VARCHAR(16) NOT NULL DEFAULT 'ETHERNET' CHECK (link_type IN ('ETHERNET', 'FIBER', 'WIRELESS', 'VPN', 'VIRTUAL')),
    bandwidth_bps       BIGINT      CHECK (bandwidth_bps >= 0),
    description         VARCHAR(255),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_link_not_self CHECK (source_device_id <> target_device_id)
);
-- One documented link per unordered device/interface pair.
CREATE UNIQUE INDEX ux_link_pair ON network_link (
    LEAST(source_device_id, target_device_id), GREATEST(source_device_id, target_device_id),
    COALESCE(source_interface_id, '00000000-0000-0000-0000-000000000000'::uuid),
    COALESCE(target_interface_id, '00000000-0000-0000-0000-000000000000'::uuid));
CREATE INDEX ix_link_target ON network_link (target_device_id);

-- ---------------------------------------------------------------- discovery
-- Allow-list of ranges an ADMIN explicitly approved. Discovery jobs must fall inside one.
CREATE TABLE authorized_network (
    id          UUID         PRIMARY KEY,
    cidr        CIDR         NOT NULL UNIQUE,
    description VARCHAR(255) NOT NULL,
    approved_by UUID         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- Server-side guard: max /16 (65,536 addresses) per approved range.
    CONSTRAINT ck_authorized_size CHECK (family(cidr) = 4 AND masklen(cidr) >= 16)
);

CREATE TABLE discovery_job (
    id                    UUID        PRIMARY KEY,
    authorized_network_id UUID        NOT NULL REFERENCES authorized_network (id),
    cidr                  CIDR        NOT NULL,
    status                VARCHAR(16) NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    use_snmp              BOOLEAN     NOT NULL DEFAULT FALSE,
    credential_id         UUID        REFERENCES device_credential (id) ON DELETE SET NULL,
    timeout_ms            INTEGER     NOT NULL DEFAULT 1000 CHECK (timeout_ms BETWEEN 100 AND 10000),
    rate_limit_pps        INTEGER     NOT NULL DEFAULT 20   CHECK (rate_limit_pps BETWEEN 1 AND 200),
    total_hosts           INTEGER     NOT NULL DEFAULT 0,
    scanned_hosts         INTEGER     NOT NULL DEFAULT 0,
    found_hosts           INTEGER     NOT NULL DEFAULT 0,
    requested_by          UUID        NOT NULL,
    error_message         TEXT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at            TIMESTAMPTZ,
    finished_at           TIMESTAMPTZ,
    -- A single job never covers more than 1,024 addresses.
    CONSTRAINT ck_job_size CHECK (family(cidr) = 4 AND masklen(cidr) >= 22)
);
CREATE INDEX ix_discovery_job_created ON discovery_job (created_at DESC);

CREATE TABLE discovered_host (
    id                 UUID        PRIMARY KEY,
    job_id             UUID        NOT NULL REFERENCES discovery_job (id) ON DELETE CASCADE,
    ip_address         INET        NOT NULL,
    mac_address        MACADDR,
    hostname           VARCHAR(255),       -- reverse DNS when available
    rtt_ms             NUMERIC(10, 3),
    sys_name           VARCHAR(255),
    sys_descr          TEXT,
    sys_object_id      VARCHAR(128),
    vendor             VARCHAR(100),
    suggested_type     VARCHAR(16),
    type_confidence    VARCHAR(8) CHECK (type_confidence IN ('HIGH', 'MEDIUM', 'LOW')),
    status             VARCHAR(16) NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW', 'IMPORTED', 'IGNORED', 'ALREADY_KNOWN')),
    imported_device_id UUID        REFERENCES network_device (id) ON DELETE SET NULL,
    discovered_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ux_discovered_host UNIQUE (job_id, ip_address)
);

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

-- The analytics read-only role gets SELECT on inventory by default privileges;
-- credentials (even encrypted) are excluded from that read model.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'analytics_svc') THEN
        REVOKE ALL ON device_credential FROM analytics_svc;
    END IF;
END
$$;
