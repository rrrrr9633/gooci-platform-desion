package com.yanwei.archive.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yanwei.archive.domain.ArchiveTreeNode;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ArchiveTreeMapper extends BaseMapper<ArchiveTreeNode> {
}
