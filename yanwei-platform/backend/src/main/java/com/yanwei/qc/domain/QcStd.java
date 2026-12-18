package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName QcStd
 * @Description 检验标准区间 TD_QC_STD
 */
@Getter
@Setter
@TableName("TD_QC_STD")
public class QcStd {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("GRADE_CODE")
    private String gradeCode;
    @TableField("PROD_TYPE")
    private String prodType;
    @TableField("ITEM_NAME")
    private String itemName;
    @TableField("UNIT")
    private String unit;
    @TableField("STD_REF")
    private String stdRef;
    @TableField("LO_VAL")
    private BigDecimal loVal;
    @TableField("HI_VAL")
    private BigDecimal hiVal;
    @TableField("DEC_PLACES")
    private Integer decPlaces;
    @TableField("MARGIN")
    private String margin;
    @TableField("AUTO_GEN")
    private Integer autoGen;
    @TableField("SORT_NO")
    private Integer sortNo;
    @TableField("VER")
    private String ver;
    @TableField("STATUS")
    private String status;
}
