package com.gooci.console.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.AppOpen;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * @ClassName AppOpenMapper
 * @Description 企业已开通 APP
 * @author GooCi
 * @date 2026-03-25
 */
@Mapper
public interface AppOpenMapper extends BaseMapper<AppOpen> {

    @InterceptorIgnore(blockAttack = "true")
    @Select("""
            SELECT ID, APP_CODE, APP_NAME, SORT_NO, HIDE_FLAG, ENTRY_PATH, TARGET_URL,
                   CRT_USR_ID, CRT_USR_NAME, CRT_TIME, UPD_USR_ID, UPD_USR_NAME, UPD_TIME,
                   TS_ENTER_ID, IS_DELETE AS deleted
            FROM TM_APP_OPEN
            WHERE TS_ENTER_ID = #{enterId} AND APP_CODE = #{appCode}
            LIMIT 1
            """)
    AppOpen findAny(@Param("enterId") String enterId, @Param("appCode") String appCode);

    @Update("UPDATE TM_APP_OPEN SET IS_DELETE = '0' WHERE ID = #{id}")
    int restoreById(@Param("id") String id);
}
