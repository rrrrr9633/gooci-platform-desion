package com.gooci.console.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gooci.console.domain.CustomRequestAsk;
import org.apache.ibatis.annotations.Mapper;

/**
 * @ClassName CustomRequestAskMapper
 * @Description 定制需求提出租户
 * @author GooCi
 * @date 2026-12-13
 */
@Mapper
public interface CustomRequestAskMapper extends BaseMapper<CustomRequestAsk> {
}
