package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName QcTpl
 * @Description 报告模板 TD_QC_TPL
 */
@Getter
@Setter
@TableName("TD_QC_TPL")
public class QcTpl {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("TPL_CODE")
    private String tplCode;
    @TableField("TPL_NAME")
    private String tplName;
    @TableField("RPT_TYPE")
    private String rptType;
    @TableField("VER")
    private String ver;
    @TableField("STATUS")
    private String status;
    @TableField("IS_DEF")
    private Integer isDef;
    @TableField("COMPANY")
    private String company;
    @TableField("TITLE")
    private String title;
    @TableField("LAYOUT_JSON")
    private String layoutJson;
    @TableField("OPERATOR")
    private String operator;
    @TableField("UPDATED_AT")
    private String updatedAt;
}
