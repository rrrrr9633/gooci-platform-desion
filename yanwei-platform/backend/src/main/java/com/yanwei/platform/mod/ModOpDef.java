package com.yanwei.platform.mod;

/**
 * 清单里的一条能力。risk=read 只查；write 会改库。
 */
public record ModOpDef(String name, String risk, String args, String note) {
}
