package io.dsh.runtime.control;

/** Implemented by the isolated Worker dispatcher, never by evaluating source in the API process. */
@FunctionalInterface
public interface SourceValidator {
    void validate(String sourceName, String source);
}
