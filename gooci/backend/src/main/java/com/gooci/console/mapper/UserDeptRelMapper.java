package com.gooci.console.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.UserDeptRel;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

/**
 * @ClassName UserDeptRelMapper
 * @Description 用户部门关系
 * @author GooCi
 * @date 2026-03-23
 */
@Mapper
public interface UserDeptRelMapper extends BaseMapper<UserDeptRel> {
    /** Restore only the matching tenant's logically deleted membership, keeping its original ID. */
    @Update("""
            UPDATE TR_USER_DEPT SET IS_DELETE = '0', UPD_TIME = CURRENT_TIMESTAMP
            WHERE TS_ENTER_ID = #{tsEnterId} AND TM_SYS_USER_ID = #{tmSysUserId}
              AND TM_DEPT_ID = #{tmDeptId} AND IS_DELETE = '1'
            """)
    int restoreMembership(UserDeptRel membership);
}
