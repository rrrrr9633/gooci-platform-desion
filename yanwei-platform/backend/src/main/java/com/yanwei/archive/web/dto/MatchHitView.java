package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName MatchHitView
 * @Description 试算命中的一条规则
 */
@Getter
@Setter
public class MatchHitView {
    private Long ruleId;
    private String dwgPat;
    private String material;
    private String partType;
    private Long tplId;
    private String tplName;
    private String matchMode;
    private Long docId;
}
