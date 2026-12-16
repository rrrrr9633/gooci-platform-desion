package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName BizAppTileView
 * @Description 工业 APP 快捷入口一块。只有已植入且带入口路径的模块会出现
 * @author GooCi
 * @date 2026-03-26
 */
@Getter
@Setter
public class BizAppTileView {

    private String appCode;

    /** 客户自研及中台植入为 TENANT，其余为 CORE。 */
    private String appKind;

    private String appName;

    private String entryPath;

    private String publicUrl;

    private String hideFlag;

    /** 首页砖块：没中台授权的 AI 功能不摆出来。配置入口仍返回。 */
    private Boolean canLaunch;
}
