package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName QcItem
 * @Description 质检实测项目 TD_QC_ITEM
 */
@Getter
@Setter
@TableName("TD_QC_ITEM")
public class QcItem {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("TASK_ID")
    private Long taskId;
    @TableField("LINE_NO")
    private Integer lineNo;
    @TableField("ITEM_NAME")
    private String itemName;
    @TableField("UNIT")
    private String unit;
    @TableField("STD_TEXT")
    private String stdText;
    @TableField("LO_VAL")
    private BigDecimal loVal;
    @TableField("HI_VAL")
    private BigDecimal hiVal;
    @TableField("DEC_PLACES")
    private Integer decPlaces;
    @TableField("STD_REF")
    private String stdRef;
    @TableField("V1")
    private String v1;
    @TableField("V2")
    private String v2;
    @TableField("V3")
    private String v3;
    @TableField("LOCK1")
    private Integer lock1;
    @TableField("LOCK2")
    private Integer lock2;
    @TableField("LOCK3")
    private Integer lock3;
    @TableField("JUDGE")
    private String judge;
}
