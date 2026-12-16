CREATE TABLE principals (
    id uuid PRIMARY KEY,
    display_name varchar(160) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE external_identities (
    issuer varchar(512) NOT NULL,
    subject varchar(512) NOT NULL,
    principal_id uuid NOT NULL REFERENCES principals(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (issuer, subject)
);

CREATE INDEX external_identities_principal_idx ON external_identities(principal_id);

CREATE TABLE tenants (
    id uuid PRIMARY KEY,
    name varchar(160) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE tenant_members (
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    principal_id uuid NOT NULL REFERENCES principals(id),
    role varchar(16) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, principal_id)
);

CREATE INDEX tenant_members_principal_idx ON tenant_members(principal_id, tenant_id);

CREATE TABLE apps (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    name varchar(160) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);

CREATE TABLE app_grants (
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    principal_id uuid NOT NULL,
    role varchar(16) NOT NULL CHECK (role IN ('OWNER', 'EDITOR', 'VIEWER')),
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (app_id, principal_id),
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id),
    FOREIGN KEY (tenant_id, principal_id) REFERENCES tenant_members(tenant_id, principal_id)
);

CREATE INDEX app_grants_principal_idx ON app_grants(tenant_id, principal_id, app_id);

CREATE TABLE assertion_replays (
    namespace varchar(512) NOT NULL,
    jti varchar(300) NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (namespace, jti)
);

CREATE INDEX assertion_replays_expiry_idx ON assertion_replays(expires_at);
