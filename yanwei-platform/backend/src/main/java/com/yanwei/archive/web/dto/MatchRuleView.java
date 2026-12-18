package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName MatchRuleView
 * @Description 一条匹配规则（读写同一套字段）
 */
@Getter
@Setter
public class MatchRuleView {
    private Long id;
    private String dwgPat;
    private String material;
    private String partType;
    private Long tplId;
    private String tplName;
    private String matchMode;
    private String lastHitAt;
    private String lastHit;
    private Integer sortNo;
}
