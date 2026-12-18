package com.yanwei.qc.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName QcTask
 * @Description 质检任务 TD_QC_TASK
 */
@Getter
@Setter
@TableName("TD_QC_TASK")
public class QcTask {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("TASK_NO")
    private String taskNo;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NAME")
    private String name;
    @TableField("SPEC")
    private String spec;
    @TableField("BATCH_NO")
    private String batchNo;
    @TableField("QTY")
    private Integer qty;
    @TableField("INSPECT_TYPE")
    private String inspectType;
    @TableField("STATUS")
    private String status;
    @TableField("INSPECTOR")
    private String inspector;
    @TableField("CREATED_AT")
    private String createdAt;
    @TableField("CUST_NAME")
    private String custName;
    @TableField("MATERIAL")
    private String material;
    @TableField("STD_REF")
    private String stdRef;
    @TableField("EQUIPMENT")
    private String equipment;
    @TableField("TEMPERATURE")
    private String temperature;
    @TableField("HUMIDITY")
    private String humidity;
    @TableField("INSPECT_DATE")
    private String inspectDate;
    @TableField("DUE_DATE")
    private String dueDate;
    @TableField("CONCLUSION")
    private String conclusion;
    @TableField("NOTE")
    private String note;
    @TableField("APPROVER")
    private String approver;
    @TableField("SOURCE")
    private String source;
    @TableField("REPORT_NO")
    private String reportNo;
}
