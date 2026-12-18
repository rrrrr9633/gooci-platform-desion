package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName TreeNodeView
 * @Description 报告中心待生成树节点
 */
@Getter
@Setter
public class TreeNodeView {
    private String code;
    private String name;
    private Integer qty;
    private List<TreeNodeView> children = new ArrayList<>();
}
