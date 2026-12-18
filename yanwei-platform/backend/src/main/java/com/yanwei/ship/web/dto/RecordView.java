package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RecordView
 * @Description 发货记录行
 */
@Getter
@Setter
public class RecordView {
    private Long id;
    private Long noteId;
    private Long reportId;
    private String shipNo;
    private String shipDate;
    private String custName;
    private String dwgNo;
    private String name;
    private Integer qty;
    private String batchNo;
    private String qcTaskNo;
    private String reportStatus;
    private String logistics;
    private String operator;
}
