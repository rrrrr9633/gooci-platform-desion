package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * 子系统办结待办。同一 sourceId 的未处理行全部关掉。
 */
@Getter
@Setter
public class HubTodoDoneReq {

    @NotBlank
    @Size(max = 50)
    private String appCode;

    @NotBlank
    @Size(max = 120)
    private String sourceId;
}
