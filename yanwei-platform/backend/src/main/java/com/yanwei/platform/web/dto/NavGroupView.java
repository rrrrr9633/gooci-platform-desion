package com.yanwei.platform.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName NavGroupView
 * @Description 导航分组
 */
@Getter
@Setter
public class NavGroupView {

    private String code;
    private String name;
    private String entryCode;
    private List<NavItemView> items = new ArrayList<>();
}
