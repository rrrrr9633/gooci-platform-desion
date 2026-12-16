CREATE TABLE data_sources (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    name varchar(160) NOT NULL,
    host varchar(253) NOT NULL,
    port integer NOT NULL CHECK (port BETWEEN 1 AND 65535),
    database_name varchar(63) NOT NULL,
    username varchar(128) NOT NULL,
    ssl_mode varchar(20) NOT NULL CHECK (ssl_mode IN ('disable', 'require', 'verify-full')),
    secret_ciphertext text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id)
);
CREATE TABLE data_namespaces (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    environment varchar(4) NOT NULL CHECK (environment IN ('dev', 'prod')),
    schema_name varchar(63) NOT NULL UNIQUE,
    owner_role varchar(63) NOT NULL UNIQUE,
    UNIQUE (tenant_id, datasource_id, environment),
    UNIQUE (tenant_id, datasource_id, id),
    FOREIGN KEY (tenant_id, datasource_id) REFERENCES data_sources(tenant_id, id)
);
CREATE TABLE data_bindings (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    datasource_id uuid NOT NULL,
    namespace_id uuid NOT NULL,
    environment varchar(4) NOT NULL CHECK (environment IN ('dev', 'prod')),
    runtime_role varchar(63) NOT NULL UNIQUE,
    secret_ciphertext text NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY')),
    UNIQUE (tenant_id, app_id, environment),
    UNIQUE (tenant_id, app_id, id),
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id),
    FOREIGN KEY (tenant_id, datasource_id, namespace_id) REFERENCES data_namespaces(tenant_id, datasource_id, id)
);
CREATE TABLE data_resources (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    binding_id uuid NOT NULL,
    logical_name varchar(48) NOT NULL,
    physical_table varchar(63) NOT NULL UNIQUE,
    definition jsonb NOT NULL,
    definition_hash varchar(64) NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY')),
    UNIQUE (binding_id, logical_name),
    FOREIGN KEY (tenant_id, app_id, binding_id) REFERENCES data_bindings(tenant_id, app_id, id)
);
