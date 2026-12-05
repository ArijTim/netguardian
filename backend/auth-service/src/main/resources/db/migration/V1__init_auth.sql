-- NetGuardian — auth-service schema (schema: auth)
-- Owns users, roles and the auth audit trail.
-- The initial ADMIN account is NOT seeded here: the service creates it at startup
-- from environment variables (ADMIN_USERNAME / ADMIN_PASSWORD) so no credential lives in SQL.

CREATE TABLE roles (
    id          SMALLINT     PRIMARY KEY,
    name        VARCHAR(32)  NOT NULL UNIQUE,
    description VARCHAR(255) NOT NULL
);

INSERT INTO roles (id, name, description) VALUES
    (1, 'ADMIN',            'Full platform administration'),
    (2, 'NETWORK_ADMIN',    'Manage devices, credentials, discovery and monitoring'),
    (3, 'NETWORK_OPERATOR', 'Monitor infrastructure and manage incidents'),
    (4, 'VIEWER',           'Read-only access');

CREATE TABLE users (
    id             UUID         PRIMARY KEY,
    username       VARCHAR(50)  NOT NULL,
    email          VARCHAR(255) NOT NULL,
    password_hash  VARCHAR(100) NOT NULL,          -- BCrypt (cost 12)
    full_name      VARCHAR(120) NOT NULL,
    enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_logins  SMALLINT     NOT NULL DEFAULT 0, -- lockout counter
    locked_until   TIMESTAMPTZ,
    last_login_at  TIMESTAMPTZ,
    preferences    JSONB        NOT NULL DEFAULT '{}'::jsonb, -- theme, default time range, ...
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version        INTEGER      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_username ON users (lower(username));
CREATE UNIQUE INDEX ux_users_email    ON users (lower(email));

CREATE TABLE user_roles (
    user_id UUID     NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role_id SMALLINT NOT NULL REFERENCES roles (id),
    PRIMARY KEY (user_id, role_id)
);
CREATE INDEX ix_user_roles_role ON user_roles (role_id);

-- Same shape in every service schema (shared "common" library writes it).
CREATE TABLE audit_event (
    id             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    actor_id       UUID,
    actor_username VARCHAR(50),
    action         VARCHAR(64)  NOT NULL,   -- e.g. USER_LOGIN, USER_LOGIN_FAILED, ROLE_CHANGED
    resource_type  VARCHAR(64)  NOT NULL,
    resource_id    VARCHAR(64),
    client_ip      INET,
    details        JSONB        NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX ix_audit_event_time  ON audit_event (occurred_at DESC);
CREATE INDEX ix_audit_event_actor ON audit_event (actor_id, occurred_at DESC);
