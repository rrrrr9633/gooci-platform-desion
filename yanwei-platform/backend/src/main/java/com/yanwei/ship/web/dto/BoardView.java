package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName BoardView
 * @Description 发货进度看板
 */
@Getter
@Setter
public class BoardView {
    private String day;
    private Integer todayDue;
    private Integer todaySent;
    private Integer overdue;
    private Integer inWork;
    private Integer monthQty;
    private Integer reportPending;
    private List<CustBarView> custBars = new ArrayList<>();
    private List<RptProgView> rptProg = new ArrayList<>();
    private List<DueRowView> rows = new ArrayList<>();
}
