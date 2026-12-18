package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName SaveOpsCatalogCommand
 * @Description 维护目录行。CORE 可改上架状态；客户自研只改可见的版本或停用
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class SaveOpsCatalogCommand {

    @NotBlank(message = "请选择应用")
    private String appCode;

    @Size(max = 80, message = "应用名称过长")
    private String appName;

    @Size(max = 40, message = "版本过长")
    private String versionText;

    @Size(max = 200, message = "入口路径过长")
    private String entryPath;

    @Size(max = 16, message = "状态不正确")
    private String statusFlag;
}
