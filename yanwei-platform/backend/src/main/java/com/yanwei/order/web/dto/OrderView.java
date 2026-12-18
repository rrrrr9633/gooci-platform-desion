package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OrderView
 * @Description 销售订单对外字段
 */
@Getter
@Setter
public class OrderView {
    private Long id;
    private String orderNo;
    private String custCode;
    private String custName;
    private String realCust;
    private String parentCode;
    private String contractNo;
    private String custPo;
    private String orderDate;
    private String dueDate;
    private BigDecimal amount;
    private String payStatus;
    private String orderType;
    private String status;
    private Integer progress;
    private String addr;
    private boolean urgent;
    private List<LineView> lines = new ArrayList<>();
    private List<ShipView> ships = new ArrayList<>();
}
