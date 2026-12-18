BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL search_path = gooci_console, pg_catalog;

-- Skill content is separate from distribution: reviewing a revision never broadens its audience.
CREATE TABLE tm_ai_skill (
  skill_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  enterprise_id text NOT NULL CHECK (btrim(enterprise_id) <> ''),
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 100),
  audience text NOT NULL DEFAULT 'SELECTED' CHECK (audience IN ('ALL','SELECTED')),
  enabled boolean NOT NULL DEFAULT false,
  published_revision uuid,
  CHECK (NOT enabled OR published_revision IS NOT NULL),
  UNIQUE (enterprise_id, skill_id)
);

CREATE TABLE tm_ai_skill_revision (
  revision_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  enterprise_id text NOT NULL,
  skill_id uuid NOT NULL,
  submitted_by text NOT NULL CHECK (btrim(submitted_by) <> ''),
  source text NOT NULL CHECK (source IN ('OPS','EMPLOYEE')),
  submitted_at timestamptz NOT NULL DEFAULT now(),
  instructions text NOT NULL CHECK (length(btrim(instructions)) > 0 AND octet_length(instructions) <= 131072),
  package_bytes bytea CHECK (octet_length(package_bytes) BETWEEN 1 AND 10485760),
  FOREIGN KEY (enterprise_id, skill_id) REFERENCES tm_ai_skill(enterprise_id, skill_id),
  UNIQUE (enterprise_id, skill_id, revision_id)
);

-- A revision and its decision are append-only for the runtime role. Resubmission requires a new revision.
CREATE TABLE tr_ai_skill_review (
  enterprise_id text NOT NULL,
  skill_id uuid NOT NULL,
  revision_id uuid PRIMARY KEY,
  reviewer text NOT NULL CHECK (btrim(reviewer) <> ''),
  reviewed_at timestamptz NOT NULL DEFAULT now(),
  approved boolean NOT NULL,
  reason text NOT NULL DEFAULT '',
  CHECK (approved OR btrim(reason) <> ''),
  FOREIGN KEY (enterprise_id, skill_id, revision_id)
    REFERENCES tm_ai_skill_revision(enterprise_id, skill_id, revision_id),
  UNIQUE (enterprise_id, skill_id, revision_id, approved)
);
ALTER TABLE tm_ai_skill ADD COLUMN requires_approval boolean GENERATED ALWAYS AS (true) STORED;
ALTER TABLE tm_ai_skill ADD CONSTRAINT fk_ai_skill_approved
  FOREIGN KEY (enterprise_id, skill_id, published_revision, requires_approval)
  REFERENCES tr_ai_skill_review(enterprise_id, skill_id, revision_id, approved);

CREATE TABLE tr_ai_skill_employee (
  enterprise_id text NOT NULL,
  skill_id uuid NOT NULL,
  user_id text NOT NULL CHECK (btrim(user_id) <> ''),
  allowed boolean NOT NULL,
  PRIMARY KEY (enterprise_id, skill_id, user_id),
  FOREIGN KEY (enterprise_id, skill_id) REFERENCES tm_ai_skill(enterprise_id, skill_id)
);
CREATE INDEX ix_ai_skill_submission ON tm_ai_skill_revision(enterprise_id, submitted_by, submitted_at DESC);

-- Call only after verifying current AI entitlement and tenant membership server-side.
-- Return metadata only. Recheck exact revision before loading selected content for a turn.
CREATE FUNCTION available_ai_skills(p_enterprise text, p_user text)
RETURNS TABLE(skill_id uuid, name text, revision_id uuid)
LANGUAGE sql STABLE STRICT SECURITY INVOKER SET search_path = pg_catalog AS $$
  SELECT s.skill_id, s.name, s.published_revision
    FROM gooci_console.tm_ai_skill s
    LEFT JOIN gooci_console.tr_ai_skill_employee e
      ON e.enterprise_id = s.enterprise_id AND e.skill_id = s.skill_id AND e.user_id = p_user
   WHERE s.enterprise_id = p_enterprise AND btrim(p_user) <> '' AND s.enabled
     AND coalesce(e.allowed, s.audience = 'ALL')
   ORDER BY s.name, s.skill_id
$$;
REVOKE EXECUTE ON FUNCTION available_ai_skills(text,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION available_ai_skills(text,text) TO console_rw;
GRANT SELECT, INSERT, UPDATE ON tm_ai_skill, tr_ai_skill_employee TO console_rw;
GRANT DELETE ON tr_ai_skill_employee TO console_rw;
REVOKE UPDATE, DELETE, TRUNCATE ON tm_ai_skill_revision, tr_ai_skill_review FROM console_rw;
GRANT SELECT, INSERT ON tm_ai_skill_revision, tr_ai_skill_review TO console_rw;
-- Built-in instructions ship with the classic worker; only their policy lives here.
CREATE TABLE tm_ai_skill_builtin (
  code text PRIMARY KEY CHECK (code IN ('taste-skill', 'gooci-data')),
  enabled boolean NOT NULL DEFAULT true
);
INSERT INTO tm_ai_skill_builtin(code) VALUES ('taste-skill'), ('gooci-data');
GRANT SELECT, UPDATE(enabled) ON tm_ai_skill_builtin TO console_rw;
-- Reserved namespace for OPS-only defaults, never accepted from an employee identity.
ALTER TABLE tm_ai_skill_revision ADD CONSTRAINT ck_skill_system_source
  CHECK (enterprise_id <> '@system' OR source = 'OPS');
CREATE UNIQUE INDEX uq_skill_version_order ON tm_ai_skill_revision(skill_id, submitted_at);
CREATE TABLE tr_ai_skill_use (
  enterprise_id text NOT NULL,
  user_id text NOT NULL,
  task_id uuid NOT NULL,
  revision_id uuid NOT NULL REFERENCES tm_ai_skill_revision(revision_id),
  started_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (enterprise_id,user_id,task_id,revision_id)
);
GRANT SELECT, INSERT ON tr_ai_skill_use TO console_rw;
REVOKE UPDATE, DELETE, TRUNCATE ON tr_ai_skill_use FROM console_rw;
COMMIT;
