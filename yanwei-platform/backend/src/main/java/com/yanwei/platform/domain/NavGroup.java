package com.yanwei.platform.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName NavGroup
 * @Description 左侧导航分组，对应 TM_NAV_GROUP
 */
@Getter
@Setter
@TableName("TM_NAV_GROUP")
public class NavGroup {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("GROUP_CODE")
    private String groupCode;

    @TableField("GROUP_NAME")
    private String groupName;

    @TableField("ENTRY_CODE")
    private String entryCode;

    @TableField("SORT_NO")
    private Integer sortNo;
}
