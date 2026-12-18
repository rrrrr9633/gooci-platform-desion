package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName CustomerNodeView
 * @Description 客户树节点。散户节点带 children
 */
@Getter
@Setter
public class CustomerNodeView {
    private String code;
    private String name;
    private Integer qty;
    private String meta;
    private List<CustomerNodeView> children = new ArrayList<>();
}
