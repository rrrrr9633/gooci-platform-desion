-- Content-addressed function sources; identical content within a tenant is stored once.
CREATE TABLE app_blobs (
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    sha256 char(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    size_bytes integer NOT NULL CHECK (size_bytes BETWEEN 1 AND 262144),
    content bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, sha256)
);

-- Immutable application snapshots. The same manifest and sources map to the same revision.
CREATE TABLE app_revisions (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    digest char(64) NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
    manifest jsonb NOT NULL,
    created_by uuid NOT NULL REFERENCES principals(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, app_id, id),
    UNIQUE (app_id, digest),
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id)
);

CREATE TABLE app_revision_functions (
    revision_id uuid NOT NULL REFERENCES app_revisions(id),
    tenant_id uuid NOT NULL,
    name varchar(64) NOT NULL,
    sha256 char(64) NOT NULL,
    PRIMARY KEY (revision_id, name),
    FOREIGN KEY (tenant_id, sha256) REFERENCES app_blobs(tenant_id, sha256)
);

-- Current revision per application environment. Only dev is moved in M1; prod moves on publish.
CREATE TABLE app_environments (
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    environment varchar(4) NOT NULL CHECK (environment IN ('dev', 'prod')),
    revision_id uuid NOT NULL,
    updated_by uuid NOT NULL REFERENCES principals(id),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (app_id, environment),
    FOREIGN KEY (tenant_id, app_id, revision_id) REFERENCES app_revisions(tenant_id, app_id, id)
);

-- Built-in end-user tables in tenant/environment schemas, and their per-application grants.
ALTER TABLE data_namespaces ADD COLUMN users_ready boolean NOT NULL DEFAULT false;
ALTER TABLE data_bindings ADD COLUMN users_granted boolean NOT NULL DEFAULT false;
