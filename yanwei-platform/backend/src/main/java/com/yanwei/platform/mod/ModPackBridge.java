package com.yanwei.platform.mod;

import java.util.List;

/**
 * 业务包挂上总线的唯一方式：报身份 + 报能力表。
 */
public interface ModPackBridge {

    String pack();

    String appCode();

    String name();

    String entry();

    List<ModOp> ops();
}
