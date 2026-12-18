package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OrderCreateReq
 * @Description 新建订单 / 拆表确认入库
 */
@Getter
@Setter
public class OrderCreateReq {
    private String custCode;
    private String realCust;
    private String contractNo;
    private String custPo;
    private String orderDate;
    private String dueDate;
    private BigDecimal amount;
    private String payStatus;
    private String orderType;
    private String addr;
    private Integer urgent;
    private boolean onlySure;
    private List<LineReq> lines = new ArrayList<>();
}
