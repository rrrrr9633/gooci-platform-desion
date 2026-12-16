package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RemoveOpsAppCommand
 * @Description 运营台删除已开通应用。对客关闭后才允许删
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class RemoveOpsAppCommand {

    @NotBlank(message = "请选择企业")
    private String enterId;

    @NotBlank(message = "请选择模块")
    private String appCode;
}
