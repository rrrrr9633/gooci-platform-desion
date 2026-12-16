package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OpsAuditExportView
 * @Description 审计日志导出文本
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsAuditExportView {

    private String fileName;

    private String csv;
}
