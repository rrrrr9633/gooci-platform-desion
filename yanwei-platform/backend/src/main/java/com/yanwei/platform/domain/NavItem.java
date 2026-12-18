package com.yanwei.platform.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName NavItem
 * @Description 左侧导航项，对应 TM_NAV_ITEM。entryCode 非空表示工作台砖块的落地页
 */
@Getter
@Setter
@TableName("TM_NAV_ITEM")
public class NavItem {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("GROUP_CODE")
    private String groupCode;

    @TableField("ITEM_CODE")
    private String itemCode;

    @TableField("ITEM_NAME")
    private String itemName;

    @TableField("PATH")
    private String path;

    @TableField("ENTRY_CODE")
    private String entryCode;

    @TableField("SORT_NO")
    private Integer sortNo;
}
