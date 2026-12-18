package com.yanwei.ship.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ShLine
 * @Description 发货明细 TD_SH_LINE
 */
@Getter
@Setter
@TableName("TD_SH_LINE")
public class ShLine {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("NOTE_ID")
    private Long noteId;
    @TableField("ORDER_ID")
    private Long orderId;
    @TableField("LINE_ID")
    private Long lineId;
    @TableField("ORDER_NO")
    private String orderNo;
    @TableField("LINE_NO")
    private Integer lineNo;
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
    @TableField("QTY")
    private Integer qty;
    @TableField("SENT_QTY")
    private Integer sentQty;
    @TableField("THIS_QTY")
    private Integer thisQty;
    @TableField("BATCH_NO")
    private String batchNo;
    @TableField("QC_TASK_NO")
    private String qcTaskNo;
    @TableField("QC_STATUS")
    private String qcStatus;
}
