package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName TaskView
 * @Description 检验任务对外字段
 */
@Getter
@Setter
public class TaskView {
    private Long id;
    private String taskNo;
    private String dwgNo;
    private String name;
    private String spec;
    private String batchNo;
    private Integer qty;
    private String inspectType;
    private String status;
    private String inspector;
    private String createdAt;
    private String custName;
    private String material;
    private String stdRef;
    private String equipment;
    private String temperature;
    private String humidity;
    private String inspectDate;
    private String dueDate;
    private String conclusion;
    private String note;
    private String approver;
    private String source;
    private String reportNo;
    private boolean overdue;
    private List<ItemView> items = new ArrayList<>();
}
