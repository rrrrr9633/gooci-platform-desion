package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OpsAuditVerifyView
 * @Description 哈希链校验结果。brokenAt 从最旧一条计，1 起
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsAuditVerifyView {

    private boolean ok;

    private Integer count;

    private Integer brokenAt;

    private String headShort;

    private String message;
}
