BEGIN;
SET LOCAL lock_timeout='5s';
SET LOCAL search_path=gooci_console,pg_catalog;
CREATE TABLE tm_ai_skill_draft (
  enterprise_id text NOT NULL CHECK (enterprise_id <> '@system'),
  user_id text NOT NULL,
  draft_id uuid NOT NULL DEFAULT gen_random_uuid(),
  skill_id uuid,
  name text NOT NULL CHECK (length(name)<=100),
  instructions text NOT NULL CHECK (octet_length(instructions)<=131072),
  archive text NOT NULL CHECK (length(archive)<=960000),
  saved_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(enterprise_id,user_id,draft_id),
  FOREIGN KEY(enterprise_id,skill_id) REFERENCES tm_ai_skill(enterprise_id,skill_id)
);
GRANT SELECT, INSERT, UPDATE, DELETE ON tm_ai_skill_draft TO console_rw;
ALTER TABLE tm_ai_skill_revision ADD COLUMN trigger_kind text NOT NULL DEFAULT 'manual'
  CHECK ((enterprise_id <> '@system' AND trigger_kind='manual') OR
         (enterprise_id='@system' AND trigger_kind IN ('frontend','project','always','taste-skill','gooci-data')));
CREATE UNIQUE INDEX uq_skill_system_name ON tm_ai_skill(name) WHERE enterprise_id='@system';
COMMIT;
