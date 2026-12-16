package com.gooci.console.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.OpsAuditLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * @ClassName OpsAuditLogMapper
 * @Description 审计日志访问。尾行加锁保证哈希链串行
 * @author GooCi
 * @date 2026-12-13
 */
@Mapper
public interface OpsAuditLogMapper extends BaseMapper<OpsAuditLog> {

    @Select("SELECT * FROM TS_OPS_AUDIT ORDER BY SEQ_NO DESC LIMIT 1 FOR UPDATE")
    OpsAuditLog lockTail();
}
