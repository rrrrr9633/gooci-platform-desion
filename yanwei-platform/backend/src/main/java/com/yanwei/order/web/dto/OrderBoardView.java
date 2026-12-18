package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OrderBoardView
 * @Description 订单列表 + 状态页签计数
 */
@Getter
@Setter
public class OrderBoardView {
    private List<OrderView> rows = new ArrayList<>();
    private List<TabView> tabs = new ArrayList<>();
}
