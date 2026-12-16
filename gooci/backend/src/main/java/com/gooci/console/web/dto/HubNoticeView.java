package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 上报回执。written 是本轮写入/更新的人数。
 */
@Getter
@Setter
public class HubNoticeView {

    private String protocol = "gooci.hub.notice/v1";

    private int written;
}
