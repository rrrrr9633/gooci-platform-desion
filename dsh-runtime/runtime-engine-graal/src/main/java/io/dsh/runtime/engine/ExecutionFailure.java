package io.dsh.runtime.engine;

/**
 * Stable public codes; guest stack traces and host exceptions are never response payloads.
 * {@code detail} is the guest-visible error text and {@code location} its position in the application module;
 * both are development diagnostics and must not be shown to end users.
 */
public final class ExecutionFailure extends RuntimeException {
    public enum Code { INVALID_INPUT, INVALID_MODULE, INVALID_RESULT, SCRIPT_ERROR, RESOURCE_LIMIT, DEADLINE_EXCEEDED, SANDBOX_UNAVAILABLE }
    public record Location(String file, int line, int column) {}
    private final Code code;
    private final String detail;
    private final Location location;
    public ExecutionFailure(Code code, String message) { this(code, message, null, null, null); }
    public ExecutionFailure(Code code, String message, Throwable cause) { this(code, message, cause, null, null); }
    public ExecutionFailure(Code code, String message, Throwable cause, String detail, Location location) {
        super(message, cause); this.code = code; this.detail = detail; this.location = location;
    }
    public Code code() { return code; }
    public String detail() { return detail; }
    public Location location() { return location; }
}
