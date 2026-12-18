package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName MatchTplOpt
 * @Description 规则可绑定的填参当前版
 */
@Getter
@Setter
public class MatchTplOpt {
    private Long id;
    private String name;
    private String dwgNo;
    private String material;
}
