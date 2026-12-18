-- Incremental migration, after console_pg.sql. Catalog only, no enterprise grants.
BEGIN;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '20s';
INSERT INTO gooci_console.tm_app_catalog
    (id, app_code, short_code, app_name, app_kind, status_flag, crt_time, is_delete)
SELECT gen_random_uuid()::text, code, code, label, 'CORE', 'listed', now(), '0'
FROM (VALUES ('AI_ZHIGU', '智谷 AI'), ('AI_HUB', 'GOOCI AI')) AS apps(code, label)
ON CONFLICT (app_code) DO NOTHING;
-- Conflicting ownership or a disabled entry requires an explicit operator decision.
DO $verify$
BEGIN
    IF (SELECT count(*) FROM gooci_console.tm_app_catalog
        WHERE app_code IN ('AI_ZHIGU','AI_HUB') AND short_code=app_code
          AND app_kind='CORE' AND ts_enter_id IS NULL AND is_delete='0'
          AND status_flag='listed' AND btrim(app_name)<>'') <> 2 THEN
        RAISE EXCEPTION 'AI catalog ownership or status mismatch; existing rows not changed';
    END IF;
END
$verify$;
COMMIT;
