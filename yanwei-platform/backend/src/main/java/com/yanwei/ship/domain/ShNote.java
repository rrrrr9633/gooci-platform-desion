package com.yanwei.ship.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ShNote
 * @Description 发货单 TD_SH_NOTE
 */
@Getter
@Setter
@TableName("TD_SH_NOTE")
public class ShNote {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("SHIP_NO")
    private String shipNo;
    @TableField("SHIP_DATE")
    private String shipDate;
    @TableField("STATUS")
    private String status;
    @TableField("LOGISTICS")
    private String logistics;
    @TableField("WAYBILL")
    private String waybill;
    @TableField("RECEIVER")
    private String receiver;
    @TableField("ADDR")
    private String addr;
    @TableField("OPERATOR")
    private String operator;
    @TableField("FIT_OK")
    private Integer fitOk;
    @TableField("NEED_CERT")
    private Integer needCert;
    @TableField("NEED_QC")
    private Integer needQc;
    @TableField("NEED_MAT")
    private Integer needMat;
    @TableField("CUST_LABEL")
    private String custLabel;
}
