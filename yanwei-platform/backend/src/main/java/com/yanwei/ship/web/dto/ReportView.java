package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ReportView
 * @Description 随货报告对外字段
 */
@Getter
@Setter
public class ReportView {
    private Long id;
    private Long noteId;
    private Long lineId;
    private String shipNo;
    private String orderNo;
    private String custName;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private String batchNo;
    private Integer qty;
    private String rptType;
    private String template;
    private String rptNo;
    private String status;
    private Integer printCount;
    private String operator;
}
