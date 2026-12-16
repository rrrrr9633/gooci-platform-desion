package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OpsCatalogBoardView
 * @Description 应用与版本页：清单加 KPI
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsCatalogBoardView {

    private List<OpsCatalogRowView> rows = new ArrayList<>();

    private int coverEnterCount;
}
