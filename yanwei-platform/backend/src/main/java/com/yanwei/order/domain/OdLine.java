package com.yanwei.order.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OdLine
 * @Description 订单明细 TD_OD_LINE
 */
@Getter
@Setter
@TableName("TD_OD_LINE")
public class OdLine {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("ORDER_ID")
    private Long orderId;
    @TableField("LINE_NO")
    private Integer lineNo;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NAME")
    private String name;
    @TableField("SPEC")
    private String spec;
    @TableField("MATERIAL")
    private String material;
    @TableField("UPGRADE_MAT")
    private String upgradeMat;
    @TableField("HEAT")
    private String heat;
    @TableField("QTY")
    private Integer qty;
    @TableField("DUE_DATE")
    private String dueDate;
    @TableField("DWG_VER")
    private String dwgVer;
    @TableField("DWG_STATE")
    private String dwgState;
    @TableField("SENT_QTY")
    private Integer sentQty;
}
