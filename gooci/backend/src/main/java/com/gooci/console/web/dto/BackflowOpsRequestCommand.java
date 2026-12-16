package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName BackflowOpsRequestCommand
 * @Description 把待评估的定制需求转成回流申请。必须是该租户自己提过的
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class BackflowOpsRequestCommand {

    @NotBlank(message = "请选择需求")
    private String reqNo;
}
