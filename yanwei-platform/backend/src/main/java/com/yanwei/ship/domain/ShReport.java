package com.yanwei.ship.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ShReport
 * @Description 发货随货报告 TD_SH_REPORT
 */
@Getter
@Setter
@TableName("TD_SH_REPORT")
public class ShReport {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("NOTE_ID")
    private Long noteId;
    @TableField("LINE_ID")
    private Long lineId;
    @TableField("SHIP_NO")
    private String shipNo;
    @TableField("ORDER_NO")
    private String orderNo;
    @TableField("CUST_NAME")
    private String custName;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NAME")
    private String name;
    @TableField("SPEC")
    private String spec;
    @TableField("MATERIAL")
    private String material;
    @TableField("BATCH_NO")
    private String batchNo;
    @TableField("QTY")
    private Integer qty;
    @TableField("RPT_TYPE")
    private String rptType;
    @TableField("TEMPLATE")
    private String template;
    @TableField("RPT_NO")
    private String rptNo;
    @TableField("STATUS")
    private String status;
    @TableField("PRINT_COUNT")
    private Integer printCount;
    @TableField("OPERATOR")
    private String operator;
}
