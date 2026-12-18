BEGIN;
SET LOCAL lock_timeout='4s';
SET LOCAL search_path=pg_catalog,gooci_console;
CREATE TABLE IF NOT EXISTS gooci_console.tm_ai_origin_default (
    version varchar(8) PRIMARY KEY CHECK (version IN ('CLASSIC','ZHIGU')),
    public_origin varchar(255) NOT NULL CHECK (public_origin <> '')
);
CREATE TABLE IF NOT EXISTS gooci_console.tm_ai_origin_override (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_enter(id),
    version varchar(8) NOT NULL CHECK (version IN ('CLASSIC','ZHIGU')),
    public_origin varchar(255) NOT NULL CHECK (public_origin <> ''),
    PRIMARY KEY (ts_enter_id,version)
);
-- Preserve old dedicated classic deployments once only. Never re-create an override after reset.
DO $migration$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM gooci_console.tm_ai_origin_default WHERE version='CLASSIC') THEN
        INSERT INTO gooci_console.tm_ai_origin_override(ts_enter_id,version,public_origin)
        SELECT ts_enter_id,'CLASSIC',public_origin FROM gooci_console.tm_cloud_deployment
        WHERE public_origin <> 'http://127.0.0.1:20004' ON CONFLICT DO NOTHING;
    END IF;
END $migration$;
-- Seed local defaults only when this installation has the registered local classic endpoint.
INSERT INTO gooci_console.tm_ai_origin_default(version,public_origin)
SELECT * FROM (VALUES ('CLASSIC','http://127.0.0.1:20004'),('ZHIGU','http://127.0.0.1:20010')) t(version,public_origin)
WHERE EXISTS (SELECT FROM gooci_console.tm_cloud_deployment WHERE public_origin='http://127.0.0.1:20004')
ON CONFLICT DO NOTHING;
COMMIT;
