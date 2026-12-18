package com.gooci.console.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.AppCatalog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * @ClassName AppCatalogMapper
 * @Description 平台应用目录
 * @author GooCi
 * @date 2026-12-13
 */
@Mapper
public interface AppCatalogMapper extends BaseMapper<AppCatalog> {

    @InterceptorIgnore(blockAttack = "true")
    @Select("""
            SELECT ID, APP_CODE, SHORT_CODE, APP_NAME, APP_KIND, VERSION_TEXT, ENTRY_PATH, STATUS_FLAG,
                   CRT_USR_ID, CRT_USR_NAME, CRT_TIME, UPD_USR_ID, UPD_USR_NAME, UPD_TIME,
                   TS_ENTER_ID, IS_DELETE AS deleted
            FROM TM_APP_CATALOG
            WHERE APP_CODE = #{appCode}
            LIMIT 1
            """)
    AppCatalog findAny(@Param("appCode") String appCode);

    @InterceptorIgnore(blockAttack = "true")
    @Select("""
            SELECT ID, APP_CODE, SHORT_CODE, APP_NAME, APP_KIND, VERSION_TEXT, ENTRY_PATH, STATUS_FLAG,
                   CRT_USR_ID, CRT_USR_NAME, CRT_TIME, UPD_USR_ID, UPD_USR_NAME, UPD_TIME,
                   TS_ENTER_ID, IS_DELETE AS deleted
            FROM TM_APP_CATALOG
            WHERE APP_CODE = #{appCode}
            LIMIT 1
            FOR UPDATE
            """)
    AppCatalog lockAny(@Param("appCode") String appCode);

    @Update("UPDATE TM_APP_CATALOG SET IS_DELETE = '0' WHERE ID = #{id}")
    int restoreById(@Param("id") String id);
}
