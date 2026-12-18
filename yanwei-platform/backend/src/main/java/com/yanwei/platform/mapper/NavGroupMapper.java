package com.yanwei.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yanwei.platform.domain.NavGroup;
import org.apache.ibatis.annotations.Mapper;

/**
 * @ClassName NavGroupMapper
 * @Description 导航分组持久化
 */
@Mapper
public interface NavGroupMapper extends BaseMapper<NavGroup> {
}
