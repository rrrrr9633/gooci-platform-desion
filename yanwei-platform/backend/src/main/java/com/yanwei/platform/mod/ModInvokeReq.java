package com.yanwei.platform.mod;

import java.util.Map;
import lombok.Getter;
import lombok.Setter;

/**
 * 中台点名调用。pack + op 必须在清单里。
 */
@Getter
@Setter
public class ModInvokeReq {

    private String pack;
    private String op;
    private Map<String, Object> args;
}
