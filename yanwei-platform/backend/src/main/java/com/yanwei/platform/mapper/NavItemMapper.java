package com.yanwei.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yanwei.platform.domain.NavItem;
import org.apache.ibatis.annotations.Mapper;

/**
 * @ClassName NavItemMapper
 * @Description 导航项持久化
 */
@Mapper
public interface NavItemMapper extends BaseMapper<NavItem> {
}
