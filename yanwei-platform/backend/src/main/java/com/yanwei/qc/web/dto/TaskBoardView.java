package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName TaskBoardView
 * @Description 检验任务列表 + 页签计数
 */
@Getter
@Setter
public class TaskBoardView {
    private List<TaskView> rows = new ArrayList<>();
    private List<TabView> tabs = new ArrayList<>();
    private Integer todayQty;
    private Integer overdueQty;
    private List<String> overdueNos = new ArrayList<>();
    private List<String> custs = new ArrayList<>();
    private List<String> types = new ArrayList<>();
    private List<String> grades = new ArrayList<>();
    private List<String> prodTypes = new ArrayList<>();
}
