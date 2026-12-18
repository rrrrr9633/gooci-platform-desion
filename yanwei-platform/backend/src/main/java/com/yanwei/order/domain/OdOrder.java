package com.yanwei.order.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName OdOrder
 * @Description 销售订单 TD_OD_ORDER
 */
@Getter
@Setter
@TableName("TD_OD_ORDER")
public class OdOrder {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("ORDER_NO")
    private String orderNo;
    @TableField("CUST_CODE")
    private String custCode;
    @TableField("REAL_CUST")
    private String realCust;
    @TableField("CONTRACT_NO")
    private String contractNo;
    @TableField("CUST_PO")
    private String custPo;
    @TableField("ORDER_DATE")
    private String orderDate;
    @TableField("DUE_DATE")
    private String dueDate;
    @TableField("AMOUNT")
    private BigDecimal amount;
    @TableField("PAY_STATUS")
    private String payStatus;
    @TableField("ORDER_TYPE")
    private String orderType;
    @TableField("STATUS")
    private String status;
    @TableField("PROGRESS")
    private Integer progress;
    @TableField("ADDR")
    private String addr;
    @TableField("URGENT")
    private Integer urgent;
}
