package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RetireOpsEnterCommand
 * @Description 运营台注销租户。需手输编码二次确认，软删除不可逆
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class RetireOpsEnterCommand {

    @NotBlank(message = "请选择租户")
    private String enterId;

    @NotBlank(message = "请手输租户编码确认")
    @Size(max = 50, message = "租户编码过长")
    private String enterCode;

    @NotBlank(message = "请填写备注")
    @Size(max = 200, message = "备注过长")
    private String remark;
}
