package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName CreateOpsCoreAppCommand
 * @Description 新建平台 CORE 应用。写目录，不自动开通给租户
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class CreateOpsCoreAppCommand {

    @NotBlank(message = "请填写应用码")
    @Size(max = 40, message = "应用码过长")
    private String appCode;

    @NotBlank(message = "请填写应用名称")
    @Size(max = 80, message = "应用名称过长")
    private String appName;

    @Size(max = 40, message = "版本过长")
    private String versionText;

    @Size(max = 200, message = "入口路径过长")
    private String entryPath;
}
