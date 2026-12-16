package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 中台看到的一只已开通业务包。apiOrigin 是模块总线地址，不是浏览器页。
 */
@Getter
@Setter
public class AiPackView {

    private String appCode;

    private String appName;

    private String pack;

    private String protocol;

    private String apiOrigin;

    private String skill;

    private boolean bound;
}
