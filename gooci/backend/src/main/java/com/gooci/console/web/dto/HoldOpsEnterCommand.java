package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName HoldOpsEnterCommand
 * @Description 运营台人工续费。不改实名认证字段
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class HoldOpsEnterCommand {

    @NotBlank(message = "请选择租户")
    private String enterId;

    @NotBlank(message = "请选择原因")
    @Size(max = 50, message = "原因过长")
    private String reason;

    @NotBlank(message = "请填写复核日")
    @Size(max = 20, message = "复核日过长")
    private String untilDate;

    @NotBlank(message = "请填写备注")
    @Size(max = 200, message = "备注过长")
    private String remark;
}
