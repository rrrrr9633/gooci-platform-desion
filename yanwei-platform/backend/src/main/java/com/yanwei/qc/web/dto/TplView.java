package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName TplView
 * @Description 报告模板
 */
@Getter
@Setter
public class TplView {
    private Long id;
    private String tplCode;
    private String tplName;
    private String rptType;
    private String ver;
    private String status;
    private Boolean isDef;
    private String company;
    private String title;
    private String layoutJson;
    private String operator;
    private String updatedAt;
    /** 给谁用、在哪绑，页面直接展示 */
    private String bindHint;
}
