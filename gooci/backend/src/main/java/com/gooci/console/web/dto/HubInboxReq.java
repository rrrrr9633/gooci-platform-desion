package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 子系统写站内信。工作台「消息动态」读同一张表。
 */
@Getter
@Setter
public class HubInboxReq {

    @NotBlank
    @Size(max = 50)
    private String appCode;

    @Size(max = 120)
    private String sourceId;

    @Size(max = 36)
    private String enterId;

    @NotBlank
    @Size(max = 500)
    private String content;

    @Size(max = 100)
    private String publisher;

    @Size(max = 36)
    private String senderUid;

    private List<String> toUserIds = new ArrayList<>();

    private Boolean toGranted;
}
