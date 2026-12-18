package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName QcGrade
 * @Description 检验材质牌号 TD_QC_GRADE
 */
@Getter
@Setter
@TableName("TD_QC_GRADE")
public class QcGrade {

    @TableId(value = "GRADE_CODE", type = IdType.INPUT)
    private String gradeCode;
    @TableField("STD_REF")
    private String stdRef;
    @TableField("SORT_NO")
    private Integer sortNo;
}
