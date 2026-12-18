BEGIN;
SET LOCAL lock_timeout='5s';
ALTER TABLE gooci_console.tr_ai_skill_review
 ADD COLUMN IF NOT EXISTS run_python boolean NOT NULL DEFAULT false,
 ADD COLUMN IF NOT EXISTS run_js boolean NOT NULL DEFAULT false,
 ADD COLUMN IF NOT EXISTS allow_input boolean NOT NULL DEFAULT false,
 ADD COLUMN IF NOT EXISTS allow_output boolean NOT NULL DEFAULT false,
 ADD COLUMN IF NOT EXISTS memory_mb integer NOT NULL DEFAULT 512 CHECK(memory_mb BETWEEN 128 AND 512),
 ADD COLUMN IF NOT EXISTS timeout_s integer NOT NULL DEFAULT 60 CHECK(timeout_s BETWEEN 1 AND 60);
CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_script_run (
 enterprise_id text NOT NULL,user_id text NOT NULL,task_id uuid NOT NULL,
 revision_id uuid NOT NULL REFERENCES gooci_console.tm_ai_skill_revision(revision_id),
 started_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz,
 state text NOT NULL DEFAULT 'running' CHECK(state IN ('running','failed','completed','timeout','revoked')),
 PRIMARY KEY(enterprise_id,user_id,task_id,revision_id));
ALTER TABLE gooci_console.tr_ai_script_run
 DROP CONSTRAINT IF EXISTS tr_ai_script_run_state_check,
 ADD CONSTRAINT tr_ai_script_run_state_check CHECK(state IN ('queued','running','failed','completed','timeout','revoked','cancelled'));
GRANT SELECT,INSERT,UPDATE ON gooci_console.tr_ai_script_run TO console_rw;
COMMIT;
