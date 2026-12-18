package com.gooci.console.domain;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.gooci.console.common.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName AppCatalog
 * @Description 平台可见的应用目录。CORE 走发版；TENANT 只登记、不走上架
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
@TableName("TM_APP_CATALOG")
public class AppCatalog extends BaseEntity {

    @TableField("APP_CODE")
    private String appCode;

    @TableField("SHORT_CODE")
    private String shortCode;

    @TableField("APP_NAME")
    private String appName;

    @TableField("APP_KIND")
    private String appKind;

    @TableField("VERSION_TEXT")
    private String versionText;

    @TableField("ENTRY_PATH")
    private String entryPath;

    @TableField("STATUS_FLAG")
    private String statusFlag;
}
