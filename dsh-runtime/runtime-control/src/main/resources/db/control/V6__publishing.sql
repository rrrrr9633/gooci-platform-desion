-- M4: publishing a dev revision to prod. A publish plan is immutable and records what it was computed against
-- (the current prod release and prod schema version); applying it creates a numbered release and moves the prod
-- pointer. Page bytes are kept by the DSH plugin; the runtime records the page file list and its digest.
CREATE TABLE publish_plans (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    kind varchar(16) NOT NULL CHECK (kind IN ('PUBLISH', 'ROLLBACK')),
    revision_id uuid NOT NULL,
    pages jsonb NOT NULL,
    pages_digest char(64) NOT NULL CHECK (pages_digest ~ '^[0-9a-f]{64}$'),
    -- Current prod release when planned; NULL before the first publish.
    base_release_id uuid,
    base_schema_version integer NOT NULL,
    -- Dev schema version whose definitions are the prod target (PUBLISH), or carried over (ROLLBACK).
    dev_schema_version integer NOT NULL,
    -- Prod migration of a PUBLISH plan; ROLLBACK plans never change tables.
    schema_plan_id uuid REFERENCES schema_plans(id),
    summary jsonb NOT NULL,
    blocked boolean NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING', 'APPLIED')),
    created_by uuid NOT NULL REFERENCES principals(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    release_id uuid,
    applied_at timestamptz,
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id),
    FOREIGN KEY (tenant_id, app_id, revision_id) REFERENCES app_revisions(tenant_id, app_id, id)
);
CREATE INDEX publish_plans_app_idx ON publish_plans(app_id, created_at);

-- Published versions of an application, numbered per application. A rollback is a new release with the content
-- of an earlier one; table structure never rolls back.
CREATE TABLE app_releases (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    app_id uuid NOT NULL,
    number integer NOT NULL CHECK (number > 0),
    kind varchar(16) NOT NULL CHECK (kind IN ('PUBLISH', 'ROLLBACK')),
    revision_id uuid NOT NULL,
    pages jsonb NOT NULL,
    pages_digest char(64) NOT NULL CHECK (pages_digest ~ '^[0-9a-f]{64}$'),
    schema_version integer NOT NULL,
    dev_schema_version integer NOT NULL,
    plan_id uuid NOT NULL UNIQUE REFERENCES publish_plans(id),
    rollback_of uuid REFERENCES app_releases(id),
    created_by uuid NOT NULL REFERENCES principals(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (app_id, number),
    UNIQUE (tenant_id, app_id, id),
    FOREIGN KEY (tenant_id, app_id) REFERENCES apps(tenant_id, id),
    FOREIGN KEY (tenant_id, app_id, revision_id) REFERENCES app_revisions(tenant_id, app_id, id)
);

-- The prod pointer always names its release; dev has none.
ALTER TABLE app_environments ADD COLUMN release_id uuid;
ALTER TABLE app_environments ADD CONSTRAINT app_environments_release_fk
    FOREIGN KEY (tenant_id, app_id, release_id) REFERENCES app_releases(tenant_id, app_id, id);
ALTER TABLE app_environments ADD CONSTRAINT app_environments_release_check
    CHECK ((environment = 'prod') = (release_id IS NOT NULL));
