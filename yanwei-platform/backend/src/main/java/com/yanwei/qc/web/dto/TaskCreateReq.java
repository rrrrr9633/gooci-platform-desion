package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName TaskCreateReq
 * @Description 手工新建检验单
 */
@Getter
@Setter
public class TaskCreateReq {
    private String dwgNo;
    private String name;
    private String spec;
    private String batchNo;
    private Integer qty;
    private String inspectType;
    private String prodType;
    private String custName;
    private String material;
    private String inspector;
    private String dueDate;
    private String source;
}
