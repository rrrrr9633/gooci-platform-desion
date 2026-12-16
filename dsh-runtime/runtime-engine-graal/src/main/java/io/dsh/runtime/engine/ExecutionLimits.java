package io.dsh.runtime.engine;

/** Resource limits are trusted configuration, not guest-controlled request fields. */
public record ExecutionLimits(long wallTimeMillis, long cpuTimeMillis, int heapMegabytes,
                              int isolateMegabytes, long maxStatements, int maxSourceBytes,
                              int maxInputBytes, int maxResultBytes, int maxLogBytes, int maxLogEntries) {
    public static ExecutionLimits defaults() {
        return new ExecutionLimits(10_000, 2_000, 32, 256, 2_000_000,
                256 * 1024, 64 * 1024, 64 * 1024, 8 * 1024, 64);
    }
    /** Parser/AST inspection only. Source is never evaluated with this larger, independent budget. */
    public static ExecutionLimits sourceValidation() {
        return new ExecutionLimits(10_000, 5_000, 64, 256, 40_000_000,
                256 * 1024, 64 * 1024, 64 * 1024, 8 * 1024, 64);
    }
    public ExecutionLimits {
        if (wallTimeMillis < 1 || cpuTimeMillis < 1 || heapMegabytes < 8 || isolateMegabytes < 128
                || heapMegabytes >= isolateMegabytes || maxStatements < 1 || maxSourceBytes < 1
                || maxInputBytes < 1 || maxResultBytes < 1 || maxLogBytes < 1 || maxLogEntries < 1) {
            throw new IllegalArgumentException("Invalid execution limits");
        }
    }
    public ExecutionLimits withWallTimeMillis(long milliseconds) {
        return new ExecutionLimits(milliseconds, cpuTimeMillis, heapMegabytes, isolateMegabytes,
                maxStatements, maxSourceBytes, maxInputBytes, maxResultBytes, maxLogBytes, maxLogEntries);
    }
}
