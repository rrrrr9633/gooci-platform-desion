package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName MatchBoardView
 * @Description 匹配规则页一次载入
 */
@Getter
@Setter
public class MatchBoardView {
    private List<MatchRuleView> rules;
    private List<MatchTplOpt> tpls;
}
