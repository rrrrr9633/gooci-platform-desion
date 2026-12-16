-- Inspection precedes the revision transaction; failed uploads must not move an environment pointer.
-- Store only successful checks, never source, input, credentials or a transient failure as a pass.
CREATE TABLE source_validations (
    tenant_id uuid NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    source_sha256 char(64) NOT NULL CHECK (source_sha256 ~ '^[0-9a-f]{64}$'),
    policy_version varchar(128) NOT NULL,
    validated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, source_sha256, policy_version)
);
