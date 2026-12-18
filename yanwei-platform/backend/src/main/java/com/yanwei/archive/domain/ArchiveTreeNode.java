package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchiveTreeNode
 * @Description 图档库树 TD_AR_TREE
 */
@Getter
@Setter
@TableName("TD_AR_TREE")
public class ArchiveTreeNode {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("NODE_CODE")
    private String nodeCode;
    @TableField("PARENT_CODE")
    private String parentCode;
    @TableField("NODE_NAME")
    private String nodeName;
    @TableField("QTY")
    private Integer qty;
    @TableField("SORT_NO")
    private Integer sortNo;
}
