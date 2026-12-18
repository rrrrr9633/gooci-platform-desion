package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArMatchPackItem
 * @Description 多图号分图行 TD_AR_MATCH_PACK_ITEM
 */
@Getter
@Setter
@TableName("TD_AR_MATCH_PACK_ITEM")
public class ArMatchPackItem {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("PACK_ID")
    private Long packId;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NOTE")
    private String note;
    @TableField("PART_TYPE")
    private String partType;
    @TableField("SORT_NO")
    private Integer sortNo;
}
