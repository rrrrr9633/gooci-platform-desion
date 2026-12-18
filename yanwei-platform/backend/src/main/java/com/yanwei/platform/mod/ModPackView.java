package com.yanwei.platform.mod;

import java.util.List;

/**
 * 清单里的一个业务包。appCode 对齐工作台砖块。
 */
public record ModPackView(String pack, String appCode, String name, String entry, List<ModOpDef> ops) {
}
