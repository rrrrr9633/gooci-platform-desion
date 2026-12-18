package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName DueRowView
 * @Description 待发/进度行
 */
@Getter
@Setter
public class DueRowView {
    private Long lineId;
    private Long orderId;
    private String dueDate;
    private String orderNo;
    private String custName;
    private String dwgNo;
    private String name;
    private String spec;
    private Integer qty;
    private Integer sentQty;
    private Integer pendingQty;
    private Integer progress;
    private String dueNote;
    private String status;
    private String reportStatus;
    private boolean urgent;
    private boolean overdue;
    private boolean today;
    private boolean delayed;
    private String bucket;
}
