-- Apply after console_ai_skills, console_ai_skill_drafts and console_ai_script_run.
BEGIN;
SET LOCAL lock_timeout='5s';
SET LOCAL search_path=gooci_console,pg_catalog;

-- Existing reviews get no new capabilities. New decisions are inserted atomically.
ALTER TABLE tr_ai_skill_review
  ADD COLUMN IF NOT EXISTS allow_query boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS allow_write boolean NOT NULL DEFAULT false;

-- Only a trusted selection can open this binding. Retain its small tombstone like
-- tr_ai_skill_use so a retry cannot resurrect a closed task or change its scope.
CREATE TABLE IF NOT EXISTS tr_ai_exchange_task (
  task_id uuid PRIMARY KEY,
  deployment_id text NOT NULL,
  enterprise_id text NOT NULL CHECK (enterprise_id <> '@system'),
  user_id text NOT NULL,
  session_id text NOT NULL CHECK (length(session_id) BETWEEN 1 AND 160),
  revisions uuid[] NOT NULL CHECK (cardinality(revisions) BETWEEN 1 AND 8),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '10 minutes',
  closed_at timestamptz,
  UNIQUE(enterprise_id,user_id,task_id)
);
CREATE INDEX IF NOT EXISTS ix_exchange_history ON tr_ai_exchange_task
  (enterprise_id,user_id,deployment_id,session_id,created_at DESC);
CREATE INDEX IF NOT EXISTS ix_exchange_active ON tr_ai_exchange_task(expires_at) WHERE closed_at IS NULL;

CREATE TABLE IF NOT EXISTS tr_ai_exchange_file (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  enterprise_id text NOT NULL, user_id text NOT NULL, task_id uuid NOT NULL, revision_id uuid NOT NULL,
  kind text NOT NULL CHECK (kind IN ('input','artifact')),
  -- Employee opt-in for this file only. It never replaces the live OPS allow_input check.
  model_readable boolean NOT NULL DEFAULT false CHECK (NOT model_readable OR kind='input'),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
  mime text NOT NULL CHECK (mime IN ('text/plain','text/csv','application/json')),
  body bytea NOT NULL CHECK (octet_length(body) BETWEEN 1 AND 262144),
  sha256 text NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(), expires_at timestamptz NOT NULL,
  FOREIGN KEY(enterprise_id,user_id,task_id) REFERENCES tr_ai_exchange_task(enterprise_id,user_id,task_id),
  FOREIGN KEY(enterprise_id,user_id,task_id,revision_id) REFERENCES tr_ai_skill_use(enterprise_id,user_id,task_id,revision_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_exchange_filename ON tr_ai_exchange_file(task_id,revision_id,kind,lower(name));
CREATE INDEX IF NOT EXISTS ix_exchange_quota ON tr_ai_exchange_file(enterprise_id,user_id,expires_at);
CREATE INDEX IF NOT EXISTS ix_exchange_file_expiry ON tr_ai_exchange_file(expires_at);

CREATE TABLE IF NOT EXISTS tr_ai_exchange_proposal (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  enterprise_id text NOT NULL, user_id text NOT NULL, task_id uuid NOT NULL, revision_id uuid NOT NULL,
  operation text NOT NULL CHECK (operation IN ('inbox.markRead','device.rename')),
  target_id text NOT NULL, row_version text NOT NULL,
  before_state jsonb NOT NULL, after_state jsonb NOT NULL,
  state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','confirmed','cancelled','expired')),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '15 minutes',
  decided_at timestamptz,
  CHECK ((state='pending')=(decided_at IS NULL)),
  FOREIGN KEY(enterprise_id,user_id,task_id) REFERENCES tr_ai_exchange_task(enterprise_id,user_id,task_id),
  FOREIGN KEY(enterprise_id,user_id,task_id,revision_id) REFERENCES tr_ai_skill_use(enterprise_id,user_id,task_id,revision_id),
  UNIQUE(task_id,operation,target_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_exchange_pending ON tr_ai_exchange_proposal(enterprise_id,user_id,operation,target_id) WHERE state='pending';
CREATE INDEX IF NOT EXISTS ix_exchange_proposal_expiry ON tr_ai_exchange_proposal(expires_at);

-- No credentials, prompts or file contents in the append-only event log.
CREATE TABLE IF NOT EXISTS tr_ai_exchange_audit (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  deployment_id text NOT NULL, enterprise_id text NOT NULL, user_id text NOT NULL, session_id text NOT NULL,
  task_id uuid, revision_id uuid, channel text NOT NULL, action text NOT NULL, object_id uuid,
  operation text, outcome text NOT NULL CHECK(outcome IN ('ok','denied','expired'))
);
CREATE INDEX IF NOT EXISTS ix_exchange_audit ON tr_ai_exchange_audit(enterprise_id,occurred_at DESC);

REVOKE ALL ON tr_ai_exchange_task,tr_ai_exchange_file,tr_ai_exchange_proposal,tr_ai_exchange_audit FROM PUBLIC,console_rw;
GRANT SELECT,INSERT ON tr_ai_exchange_task,tr_ai_exchange_file,tr_ai_exchange_proposal,tr_ai_exchange_audit TO console_rw;
GRANT UPDATE(closed_at) ON tr_ai_exchange_task TO console_rw;
GRANT UPDATE(state,decided_at) ON tr_ai_exchange_proposal TO console_rw;
GRANT DELETE ON tr_ai_exchange_file,tr_ai_exchange_proposal TO console_rw;
COMMIT;
