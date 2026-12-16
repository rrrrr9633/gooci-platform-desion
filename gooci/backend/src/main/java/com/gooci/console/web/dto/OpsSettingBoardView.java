package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName OpsSettingBoardView
 * @Description 平台参数清单
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class OpsSettingBoardView {

    private Integer count;

    private Integer driftedCount;

    private List<OpsSettingRowView> rows;
}
