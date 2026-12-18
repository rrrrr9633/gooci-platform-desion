package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArMatchRule
 * @Description 图纸匹配规则 TD_AR_MATCH_RULE：图号规则 + 材质 → 填参模板
 */
@Getter
@Setter
@TableName("TD_AR_MATCH_RULE")
public class ArMatchRule {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("DWG_PAT")
    private String dwgPat;
    @TableField("MATERIAL")
    private String material;
    @TableField("PART_TYPE")
    private String partType;
    @TableField("TPL_ID")
    private Long tplId;
    @TableField("TPL_NAME")
    private String tplName;
    @TableField("MATCH_MODE")
    private String matchMode;
    @TableField("LAST_HIT_AT")
    private String lastHitAt;
    @TableField("SORT_NO")
    private Integer sortNo;
}
