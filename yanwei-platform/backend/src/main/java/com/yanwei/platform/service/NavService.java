package com.yanwei.platform.service;

import com.yanwei.platform.web.dto.NavTreeView;

/**
 * @ClassName NavService
 * @Description 组装左侧导航。entryCode 来自谷器工作台砖块：draw / order / qc / delivery
 */
public interface NavService {

    /**
     * @param entryCode 工作台入口编码，可空
     * @return 分组树；landingCode 为应打开的菜单项
     */
    NavTreeView loadTree(String entryCode);
}
