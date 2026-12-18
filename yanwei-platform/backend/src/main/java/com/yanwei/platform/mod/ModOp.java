package com.yanwei.platform.mod;

import java.util.function.Function;

/**
 * 一条可被中台点名的能力。def 进清单，run 只在 invoke 时走。
 */
public record ModOp(ModOpDef def, Function<ModArgs, Object> run) {

    public static ModOp of(String name, String risk, String args, String note, Function<ModArgs, Object> run) {
        return new ModOp(new ModOpDef(name, risk, args, note), run);
    }
}
