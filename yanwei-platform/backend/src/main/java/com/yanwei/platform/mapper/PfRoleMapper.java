package com.yanwei.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yanwei.platform.domain.PfRole;
import org.apache.ibatis.annotations.Mapper;

/**
 * @ClassName PfRoleMapper
 * @Description 身份角色持久化
 */
@Mapper
public interface PfRoleMapper extends BaseMapper<PfRole> {
}
