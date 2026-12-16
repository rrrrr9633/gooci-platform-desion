-- M3: one database schema per application environment, readable names, no platform end users.
-- Tenant-shared namespaces, the _users tables and their grants are gone. Existing catalogs are not converted:
-- the runtime database is reset for M3, so refuse to run over any existing tenant, application or binding.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM tenants) OR EXISTS (SELECT 1 FROM apps) OR EXISTS (SELECT 1 FROM data_bindings) THEN
        RAISE EXCEPTION 'M3 control migration requires an empty runtime database (reset it instead of upgrading)';
    END IF;
END $$;

-- Immutable codes that make up application schema names: <tenant code>_<app code>_<environment>.
ALTER TABLE tenants ADD COLUMN code varchar(16) NOT NULL
    CHECK (code ~ '^[a-z][a-z0-9]{1,15}$' AND code NOT IN ('dsh', 'pg'));
ALTER TABLE tenants ADD CONSTRAINT tenants_code_key UNIQUE (code);
ALTER TABLE apps ADD COLUMN code varchar(32) NOT NULL CHECK (code ~ '^[a-z][a-z0-9-]{1,31}$');
ALTER TABLE apps ADD CONSTRAINT apps_tenant_code_key UNIQUE (tenant_id, code);

DROP TABLE schema_versions;
DROP TABLE schema_plans;
DROP TABLE data_resources;
DROP TABLE data_bindings;
DROP TABLE data_namespaces;

-- One application schema per (application, environment), owned by a NOLOGIN owner role, used through one
-- unprivileged LOGIN role. Schema and role names are unique in the whole database cluster.
CREATE TABLE data_bindings (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    environment varchar(4) NOT NULL CHECK (environment IN ('dev', 'prod')),
    schema_name varchar(63) NOT NULL UNIQUE,
    owner_role varchar(63) NOT NULL UNIQUE,
    runtime_role varchar(63) NOT NULL UNIQUE,
    secret_ciphertext text NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY')),
    schema_version integer NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, app_id, environment),
    UNIQUE (tenant_id, app_id, id),
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id),
    FOREIGN KEY (tenant_id, datasource_id) REFERENCES data_sources(tenant_id, id)
);

-- Entities of one binding; the table name equals the entity name (deprecated entities keep theirs until purged).
CREATE TABLE data_resources (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    binding_id uuid NOT NULL,
    logical_name varchar(48) NOT NULL,
    physical_table varchar(63) NOT NULL,
    definition jsonb NOT NULL,
    definition_hash varchar(64) NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY', 'DEPRECATED')),
    physical jsonb NOT NULL DEFAULT '{}'::jsonb,
    deprecated_since integer,
    UNIQUE (binding_id, logical_name),
    FOREIGN KEY (tenant_id, app_id, binding_id) REFERENCES data_bindings(tenant_id, app_id, id)
);

-- Immutable migration plans; apply recomputes the steps from the stored request against the unchanged base.
CREATE TABLE schema_plans (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    binding_id uuid NOT NULL REFERENCES data_bindings(id),
    base_version integer NOT NULL,
    request jsonb NOT NULL,
    steps jsonb NOT NULL,
    requires_approval boolean NOT NULL,
    blocked boolean NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING', 'APPLIED')),
    created_by uuid NOT NULL REFERENCES principals(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    applied_version integer,
    applied_at timestamptz,
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id)
);
CREATE INDEX schema_plans_binding_idx ON schema_plans(binding_id, created_at);

-- Applied schema history per binding (application + environment).
CREATE TABLE schema_versions (
    binding_id uuid NOT NULL REFERENCES data_bindings(id),
    version integer NOT NULL,
    plan_id uuid REFERENCES schema_plans(id),
    entities jsonb NOT NULL,
    digest char(64) NOT NULL,
    applied_by uuid NOT NULL REFERENCES principals(id),
    applied_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (binding_id, version)
);
