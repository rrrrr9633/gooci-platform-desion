package com.yanwei.platform.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName NavTreeView
 * @Description 左侧整棵导航。landingCode 为当前工作台入口应对应的菜单项
 */
@Getter
@Setter
public class NavTreeView {

    private String landingCode;
    private List<NavGroupView> groups = new ArrayList<>();
}
