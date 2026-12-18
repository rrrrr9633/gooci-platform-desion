package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName OpsCatalogRowView
 * @Description 应用与版本清单一行。类型 CORE 或 TENANT
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsCatalogRowView {

    private String appCode;

    private String shortCode;

    private String appName;

    private String appKind;

    private String versionText;

    private String entryPath;

    private String statusFlag;

    private String ownerEnterId;

    private String ownerEnterName;

    private Integer openEnterCount;

    /** 已有角色目录汇总，没有就不填 */
    private String resourceText;

    private String registeredDate;
}
