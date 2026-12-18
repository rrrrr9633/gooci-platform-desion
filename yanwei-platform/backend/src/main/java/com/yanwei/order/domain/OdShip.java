package com.yanwei.order.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OdShip
 * @Description 订单发货记录 TD_OD_SHIP
 */
@Getter
@Setter
@TableName("TD_OD_SHIP")
public class OdShip {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("ORDER_ID")
    private Long orderId;
    @TableField("SHIP_NO")
    private String shipNo;
    @TableField("SHIP_DATE")
    private String shipDate;
    @TableField("QTY")
    private Integer qty;
    @TableField("LOGISTICS")
    private String logistics;
    @TableField("RECEIVER")
    private String receiver;
    @TableField("STATUS")
    private String status;
}
