package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName LineView
 * @Description 订单明细对外字段
 */
@Getter
@Setter
public class LineView {
    private Long id;
    private Integer lineNo;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private String upgradeMat;
    private String heat;
    private Integer qty;
    private String dueDate;
    private String dwgVer;
    private String dwgState;
    private Integer sentQty;
    private Integer pendingQty;
    private Integer conf;
}
