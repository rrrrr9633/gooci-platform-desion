-- Apply after console_ai_access.sql.  hide_flag remains the effective switch for
-- existing clients.  A policy suspension is reversible; an OPS hide is not.
BEGIN;
SET LOCAL search_path = gooci_console, pg_catalog;
SET LOCAL lock_timeout = '5s';
LOCK TABLE tm_ai_policy, tm_app_open IN SHARE ROW EXCLUSIVE MODE;
ALTER TABLE tm_app_open ADD COLUMN IF NOT EXISTS ai_policy_hidden boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN tm_app_open.ai_policy_hidden IS '仅由 AI 策略临时隐藏；运营下线、已删除、非 AI 应用不自动恢复';

-- A normal OPS save writes hide_flag, never ai_policy_hidden. An explicit save
-- of an already hidden switch while paused must cancel automatic restoration.
CREATE OR REPLACE FUNCTION gooci_console.ai_open_manual_visibility() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, gooci_console AS $$
DECLARE current_service text;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.ai_policy_hidden IS DISTINCT FROM OLD.ai_policy_hidden THEN
    RETURN NEW;
  END IF;
  NEW.ai_policy_hidden := false;
  IF NEW.is_delete = '0' AND coalesce(NEW.hide_flag,'0') = '0' THEN
    SELECT service INTO current_service FROM tm_ai_policy WHERE ts_enter_id = NEW.ts_enter_id;
    IF current_service IS NOT NULL AND current_service NOT IN
       ('BOTH', CASE NEW.app_code WHEN 'AI_HUB' THEN 'CLASSIC' ELSE 'ZHIGU' END) THEN
      NEW.hide_flag := '1';
      NEW.ai_policy_hidden := true;
    END IF;
  END IF;
  RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS ai_open_manual_visibility ON tm_app_open;
CREATE TRIGGER ai_open_manual_visibility BEFORE INSERT OR UPDATE OF hide_flag, is_delete ON tm_app_open
  FOR EACH ROW WHEN (NEW.app_code IN ('AI_HUB','AI_ZHIGU'))
  EXECUTE FUNCTION gooci_console.ai_open_manual_visibility();

-- Take the policy decision from the same transaction as the rule replacement.
-- The controller still validates the CORE catalog and fills missing openings.
CREATE OR REPLACE FUNCTION gooci_console.sync_ai_visibility(enterprise text, enabled text) RETURNS void
LANGUAGE sql SET search_path = pg_catalog, gooci_console AS $$
  UPDATE tm_app_open AS a SET hide_flag = '1', ai_policy_hidden = true
   WHERE a.ts_enter_id = enterprise AND a.is_delete = '0' AND coalesce(a.hide_flag,'0') = '0'
     AND ((a.app_code='AI_HUB' AND enabled NOT IN ('BOTH','CLASSIC'))
       OR (a.app_code='AI_ZHIGU' AND enabled NOT IN ('BOTH','ZHIGU')));
  UPDATE tm_app_open AS a SET hide_flag = '0', ai_policy_hidden = false
   WHERE a.ts_enter_id = enterprise AND a.is_delete = '0' AND a.ai_policy_hidden AND a.hide_flag = '1'
     AND ((a.app_code='AI_HUB' AND enabled IN ('BOTH','CLASSIC'))
       OR (a.app_code='AI_ZHIGU' AND enabled IN ('BOTH','ZHIGU')));
$$;
CREATE OR REPLACE FUNCTION gooci_console.ai_policy_visibility() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, gooci_console AS $$
BEGIN
  PERFORM sync_ai_visibility(NEW.ts_enter_id, NEW.service);
  RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS ai_policy_visibility ON tm_ai_policy;
CREATE TRIGGER ai_policy_visibility AFTER INSERT OR UPDATE OF service ON tm_ai_policy
  FOR EACH ROW EXECUTE FUNCTION gooci_console.ai_policy_visibility();
-- No policy means historical authorization; never infer a manual hide was automatic.
DO $$
DECLARE policy record;
BEGIN
  FOR policy IN SELECT ts_enter_id, service FROM tm_ai_policy LOOP
    PERFORM gooci_console.sync_ai_visibility(policy.ts_enter_id, policy.service);
  END LOOP;
END $$;
COMMIT;
