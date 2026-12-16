package com.gooci.console.web.dto;

import java.util.Map;
import lombok.Getter;
import lombok.Setter;

/**
 * 中台转发一次模块调用。pack 可空，延伟砖块会按 appCode 补上。
 */
@Getter
@Setter
public class AiInvokeReq {

    private String pack;

    private String op;

    private Map<String, Object> args;
}
