package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RegisterOpsTenantAppCommand
 * @Description 登记客户自研应用给平台看。不走上架/灰度/发版
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class RegisterOpsTenantAppCommand {

    @NotBlank(message = "请选择归属租户")
    private String enterId;

    @NotBlank(message = "请填写短码")
    @Size(max = 40, message = "应用码过长")
    private String shortCode;

    @NotBlank(message = "请填写应用名称")
    @Size(max = 80, message = "应用名称过长")
    private String appName;

    @Size(max = 40, message = "版本过长")
    private String versionText;

    @Size(max = 200, message = "入口路径过长")
    private String entryPath;

    @Size(max = 16, message = "状态不正确")
    private String statusFlag;
}
