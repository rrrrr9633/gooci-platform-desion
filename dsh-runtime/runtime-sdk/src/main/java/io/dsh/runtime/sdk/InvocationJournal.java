package io.dsh.runtime.sdk;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.dsh.runtime.contract.PlatformException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Host-side record of one invocation: data-operation trace plus the first data failure and the business failure.
 * Guest code cannot clear either failure; the first one explains why the transaction could not commit.
 */
public final class InvocationJournal {
    public static final int MAX_TRACE = 120;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TraceEntry(String op, String entity, Integer affected, long ms, String code) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Location(String file, int line, int column) {}

    /** Development diagnostic. Never contains data values, SQL, credentials or host stack traces. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Diagnostic(String category, String code, String message, String operation, String entity, String field,
                             String rule, String expected, String hint, Location location) {
        public Diagnostic withLocation(Location value) {
            return new Diagnostic(category, code, message, operation, entity, field, rule, expected, hint, value);
        }
        public Diagnostic withHint(String value) {
            return new Diagnostic(category, code, message, operation, entity, field, rule, expected, hint == null ? value : hint, location);
        }
    }

    private final List<TraceEntry> trace = new ArrayList<>();
    private Diagnostic data, business, latest;

    void trace(String op, String entity, Integer affected, long ms, String code) {
        if (trace.size() < MAX_TRACE) trace.add(new TraceEntry(op, entity, affected, ms, code));
    }

    void dataFailure(String operation, PlatformException error) {
        Map<String, String> d = error.details();
        var diagnostic = new Diagnostic("DATA", error.code().name(), error.getMessage(), operation, d.get("entity"), d.get("field"),
                d.get("rule"), d.get("expected"), d.get("hint"), null);
        if (data == null) data = diagnostic;
        latest = diagnostic;
    }

    void businessFailure(Diagnostic diagnostic) {
        if (business == null) business = diagnostic;
        latest = diagnostic;
    }

    /** Attach the guest position to the diagnostic recorded by the operation that just failed. */
    void locate(Location location) {
        if (latest == null || latest.location() != null) return;
        var located = latest.withLocation(location);
        if (latest == business) business = located;
        if (latest == data) data = located;
        latest = located;
    }

    public List<TraceEntry> trace() { return List.copyOf(trace); }
    /** Business failure wins: it is the explicit outcome chosen by the function. */
    public Diagnostic latched() { return business != null ? business : data; }
}
