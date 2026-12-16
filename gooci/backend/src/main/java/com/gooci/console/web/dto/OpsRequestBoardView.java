package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OpsRequestBoardView
 * @Description 定制需求池：清单加 KPI
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsRequestBoardView {

    private List<CustomRequestRowView> rows = new ArrayList<>();

    private int receivedCount;

    private int waitCount;

    private int backflowCount;

    private int multiCount;
}
