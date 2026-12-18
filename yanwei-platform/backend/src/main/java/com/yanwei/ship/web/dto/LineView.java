package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName LineView
 * @Description 发货明细对外字段
 */
@Getter
@Setter
public class LineView {
    private Long id;
    private Long orderId;
    private Long lineId;
    private String orderNo;
    private Integer lineNo;
    private String custName;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private Integer qty;
    private Integer sentQty;
    private Integer thisQty;
    private Integer pendingQty;
    private String batchNo;
    private String qcTaskNo;
    private String qcStatus;
}
