package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName PickLineView
 * @Description 可选订单行
 */
@Getter
@Setter
public class PickLineView {
    private Long lineId;
    private Long orderId;
    private String orderNo;
    private Integer lineNo;
    private String custName;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private Integer qty;
    private Integer sentQty;
    private Integer pendingQty;
    private boolean done;
    private boolean picked;
}
