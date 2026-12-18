package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ShipView
 * @Description 订单发货记录对外字段
 */
@Getter
@Setter
public class ShipView {
    private Long id;
    private String shipNo;
    private String shipDate;
    private Integer qty;
    private String logistics;
    private String receiver;
    private String status;
}
