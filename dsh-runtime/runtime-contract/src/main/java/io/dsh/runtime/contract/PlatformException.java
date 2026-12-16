package io.dsh.runtime.contract;

import java.util.Map;

/**
 * Platform failure. {@code details} carries host-generated diagnostic names only (entity, field, rule, hint);
 * never database values, SQL text or credentials. Constructing an exception with non-empty details asserts that
 * its message is such a diagnostic too: the HTTP layer returns message and details only in that case.
 */
public class PlatformException extends RuntimeException {
    private final ErrorCode code;
    private final Map<String, String> details;
    public PlatformException(ErrorCode code, String message) { this(code, message, Map.of()); }
    public PlatformException(ErrorCode code, String message, Map<String, String> details) {
        super(message); this.code = code; this.details = Map.copyOf(details);
    }
    public ErrorCode code() { return code; }
    public Map<String, String> details() { return details; }
}
