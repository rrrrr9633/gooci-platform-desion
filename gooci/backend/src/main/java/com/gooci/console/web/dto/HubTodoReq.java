package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 子系统上报待办到工作台。幂等键 appCode + sourceId + 收件人。
 */
@Getter
@Setter
public class HubTodoReq {

    @NotBlank
    @Size(max = 50)
    private String appCode;

    @NotBlank
    @Size(max = 120)
    private String sourceId;

    @Size(max = 36)
    private String enterId;

    @Size(max = 100)
    private String bizLine;

    @Size(max = 50)
    private String taskType;

    @NotBlank
    @Size(max = 500)
    private String content;

    @Size(max = 100)
    private String senderName;

    @Size(max = 36)
    private String senderUid;

    /** 子系统页路径，如 /inspection/12。工作台点「处理」签发跳转票后打开。 */
    @Size(max = 200)
    private String handlePath;

    /** 点名谷器用户 id。空且 toGranted 时发给该砖块已授权的人。 */
    private List<String> toUserIds = new ArrayList<>();

    /** 默认 true：发给本企业已开通该 appCode 的人。 */
    private Boolean toGranted;
}
