package com.yanwei.platform.mod;

import java.util.List;

/**
 * 模块自报：协议号 + 本进程里挂上的包。
 */
public record ModManifestView(String protocol, String system, List<ModPackView> packs) {
}
