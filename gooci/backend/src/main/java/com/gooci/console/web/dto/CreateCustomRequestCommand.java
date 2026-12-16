package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName CreateCustomRequestCommand
 * @Description 租户提出定制需求。平台不能代某个租户凭空发起
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class CreateCustomRequestCommand {

    @NotBlank(message = "请填写需求内容")
    @Size(max = 200, message = "需求内容过长")
    private String content;
}
