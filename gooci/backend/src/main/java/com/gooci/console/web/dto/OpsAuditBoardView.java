package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName OpsAuditBoardView
 * @Description 审计日志列表
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsAuditBoardView {

    private Integer count;

    private Integer hours;

    private String headShort;

    private List<OpsAuditRowView> rows;
}
