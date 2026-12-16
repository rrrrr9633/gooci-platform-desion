package com.gooci.console.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.CustomRequest;
import org.apache.ibatis.annotations.Mapper;

/**
 * @ClassName CustomRequestMapper
 * @Description 定制需求池
 * @author GooCi
 * @date 2026-12-13
 */
@Mapper
public interface CustomRequestMapper extends BaseMapper<CustomRequest> {
}
