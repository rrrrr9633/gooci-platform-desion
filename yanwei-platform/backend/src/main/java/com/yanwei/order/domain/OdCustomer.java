package com.yanwei.order.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OdCustomer
 * @Description 客户归档节点 TD_OD_CUSTOMER。散户挂在 PARENT_CODE=retail 下
 */
@Getter
@Setter
@TableName("TD_OD_CUSTOMER")
public class OdCustomer {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("CUST_CODE")
    private String custCode;
    @TableField("CUST_NAME")
    private String custName;
    @TableField("FULL_NAME")
    private String fullName;
    @TableField("SHORT_CODE")
    private String shortCode;
    @TableField("PARENT_CODE")
    private String parentCode;
    @TableField("ADDR")
    private String addr;
    @TableField("SORT_NO")
    private Integer sortNo;
}
