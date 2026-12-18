package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName QcStdLog
 * @Description 标准区间变更 TD_QC_STD_LOG
 */
@Getter
@Setter
@TableName("TD_QC_STD_LOG")
public class QcStdLog {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("GRADE_CODE")
    private String gradeCode;
    @TableField("PROD_TYPE")
    private String prodType;
    @TableField("VER")
    private String ver;
    @TableField("ACTION")
    private String action;
    @TableField("DETAIL")
    private String detail;
    @TableField("OPERATOR")
    private String operator;
    @TableField("LOG_AT")
    private String logAt;
}
