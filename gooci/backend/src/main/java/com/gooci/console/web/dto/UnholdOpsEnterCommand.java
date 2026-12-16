package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName UnholdOpsEnterCommand
 * @Description 运营台解除人工续费。未认证租户解冻后列表仍显示人工续费
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class UnholdOpsEnterCommand {

    @NotBlank(message = "请选择租户")
    private String enterId;

    @NotBlank(message = "请填写备注")
    @Size(max = 200, message = "备注过长")
    private String remark;
}
