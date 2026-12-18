package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName DueBoardView
 * @Description 交期计划看板
 */
@Getter
@Setter
public class DueBoardView {
    private List<TabView> tabs = new ArrayList<>();
    private List<String> custs = new ArrayList<>();
    private List<DueRowView> rows = new ArrayList<>();
}
