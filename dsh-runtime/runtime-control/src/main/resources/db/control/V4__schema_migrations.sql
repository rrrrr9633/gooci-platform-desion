-- Entities can be deprecated (kept, hidden) before they are purged.
ALTER TABLE data_resources DROP CONSTRAINT data_resources_state_check;
ALTER TABLE data_resources ADD CONSTRAINT data_resources_state_check CHECK (state IN ('PENDING', 'READY', 'DEPRECATED'));
-- 1 = P2 layout; 2 = with updated_by/updated_at.
ALTER TABLE data_resources ADD COLUMN system_version integer NOT NULL DEFAULT 1 CHECK (system_version IN (1, 2));
-- Physical catalog: generated index names and deprecated fields with the version that deprecated them.
ALTER TABLE data_resources ADD COLUMN physical jsonb NOT NULL DEFAULT '{}'::jsonb;
ALTER TABLE data_resources ADD COLUMN deprecated_since integer;

ALTER TABLE data_bindings ADD COLUMN schema_version integer NOT NULL DEFAULT 0;

-- Tenant custom fields of the shared _users table, per namespace (tenant + datasource + environment).
ALTER TABLE data_namespaces ADD COLUMN user_fields jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE data_namespaces ADD COLUMN user_fields_version integer NOT NULL DEFAULT 0;

-- Immutable migration plans; apply recomputes the steps from the stored request against the unchanged base.
CREATE TABLE schema_plans (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    binding_id uuid NOT NULL REFERENCES data_bindings(id),
    base_version integer NOT NULL,
    base_users_version integer NOT NULL,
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

-- Applied schema history per binding (app + environment).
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
