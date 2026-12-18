package com.yanwei.platform.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName NavItemView
 * @Description 导航项。path 为前端路由
 */
@Getter
@Setter
public class NavItemView {

    private String code;
    private String name;
    private String path;
    private String entryCode;
}
