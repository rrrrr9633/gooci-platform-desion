package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class MatchRulesReq {
    private List<MatchRuleView> rules;
}
