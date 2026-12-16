package com.gooci.console.service;

import org.springframework.jdbc.core.JdbcTemplate;

/** These writes run under the enterprise lock. A grant must never match a different enterprise. */
enum ToolUpsert {
    GENERAL("""
            INSERT INTO TM_TOOL_POLICY (TS_ENTER_ID,OPEN_ID,GENERAL_FLAG) VALUES (?,?,?)
            ON CONFLICT (TS_ENTER_ID,OPEN_ID) DO UPDATE SET GENERAL_FLAG=EXCLUDED.GENERAL_FLAG
            """),
    // The unique key is (user, app), but a cross-enterprise collision must fail, not update or silently skip.
    GRANT("""
            MERGE INTO TR_USER_APP_GRANT t
            USING (VALUES (CAST(? AS VARCHAR),CAST(? AS VARCHAR),CAST(? AS VARCHAR),CAST(? AS VARCHAR),CAST(? AS VARCHAR)))
                s(id,enterprise,account,code,app_name)
            ON t.TS_ENTER_ID=s.enterprise AND t.TM_SYS_USER_ID=s.account AND t.APP_CODE=s.code
            WHEN MATCHED THEN UPDATE SET IS_DELETE='0',APP_NAME=s.app_name
            WHEN NOT MATCHED THEN INSERT (ID,TS_ENTER_ID,TM_SYS_USER_ID,APP_CODE,APP_NAME,IS_DELETE)
                VALUES (s.id,s.enterprise,s.account,s.code,s.app_name,'0')
            """),
    PUBLICATION("""
            INSERT INTO TM_TOOL_POLICY AS t (TS_ENTER_ID,OPEN_ID,OWNER_ID,REVISION_NO) VALUES (?,?,?,1)
            ON CONFLICT (TS_ENTER_ID,OPEN_ID) DO UPDATE
            SET OWNER_ID=EXCLUDED.OWNER_ID,REVISION_NO=GREATEST(1,t.REVISION_NO)
            """);

    private final String statement;

    ToolUpsert(String statement) {
        this.statement = statement;
    }

    String sql(JdbcTemplate db) {
        return statement;
    }
}
