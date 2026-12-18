package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName ReportBoardView
 * @Description 报告中心：待生成树 + 清单
 */
@Getter
@Setter
public class ReportBoardView {
    private Integer pendingQty;
    private List<TreeNodeView> tree = new ArrayList<>();
    private List<ReportView> rows = new ArrayList<>();
    private ReportView preview;
}
