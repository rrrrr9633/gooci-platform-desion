package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArFillSpec
 * @Description 填参规格行 TD_AR_FILL_SPEC
 */
@Getter
@Setter
@TableName("TD_AR_FILL_SPEC")
public class ArFillSpec {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("TPL_ID")
    private Long tplId;
    @TableField("SPEC")
    private String spec;
    @TableField("QTY")
    private Integer qty;
    @TableField("VALUES_JSON")
    private String valuesJson;
    @TableField("SORT_NO")
    private Integer sortNo;
}
