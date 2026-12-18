package com.yanwei.platform.mod;

/**
 * 调用结果。data 仍是各包原来的业务视图，不另造一层表。
 */
public record ModInvokeView(String pack, String op, Object data) {
}
