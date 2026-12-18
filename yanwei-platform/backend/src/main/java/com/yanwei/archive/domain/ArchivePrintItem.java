package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchivePrintItem
 * @Description 当前打印清单 TD_AR_PRINT_ITEM
 */
@Getter
@Setter
@TableName("TD_AR_PRINT_ITEM")
public class ArchivePrintItem {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("DOC_ID")
    private Long docId;
    @TableField("COPIES")
    private Integer copies;
    @TableField("SORT_NO")
    private Integer sortNo;
}
