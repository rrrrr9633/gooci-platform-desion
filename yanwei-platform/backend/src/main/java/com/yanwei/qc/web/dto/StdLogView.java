package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName StdLogView
 * @Description 区间变更一条
 */
@Getter
@Setter
public class StdLogView {
    private Long id;
    private String ver;
    private String action;
    private String detail;
    private String operator;
    private String logAt;
}
