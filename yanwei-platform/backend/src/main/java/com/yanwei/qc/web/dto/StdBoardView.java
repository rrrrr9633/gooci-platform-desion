package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName StdBoardView
 * @Description 检验标准区间维护页
 */
@Getter
@Setter
public class StdBoardView {
    private List<GradeView> grades = new ArrayList<>();
    private List<String> prodTypes = new ArrayList<>();
    private String grade;
    private String prodType;
    private String stdRef;
    private String ver;
    private String status;
    private List<StdRowView> rows = new ArrayList<>();
    private List<StdLogView> logs = new ArrayList<>();
}
