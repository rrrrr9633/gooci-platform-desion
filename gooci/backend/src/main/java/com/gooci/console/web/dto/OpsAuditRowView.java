package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OpsAuditRowView
 * @Description 审计日志一行
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsAuditRowView {

    private Long seqNo;

    private String occurredAt;

    private String occurredText;

    private String actorName;

    private String enterName;

    private String actionName;

    private String targetText;

    private String resultText;

    private String resultTone;

    private String chainHash;

    private String chainShort;
}
