package io.dsh.runtime.contract;

/**
 * Dispatcher-Worker protocol over the Worker's private stdin/stdout pipes, one JSON object per line. The Worker only
 * executes JavaScript: it receives no database credential, connection or data binding. Every host capability call of
 * the guest (data operations, {@code ctx.tx}, {@code ctx.fail}, diagnostic locations) travels to the dispatcher, which
 * runs it in the trusted process as the invocation's data proxy and answers on stdin.
 * <p>
 * One Worker process runs up to {@code --slots} invocations of any tenant, application and environment at a time, so
 * lines of different invocations interleave: every line after the handshake names its execution.
 * <ol>
 *   <li>Worker to dispatcher, once warmed up: {@code {"ready":true}}.</li>
 *   <li>Dispatcher to Worker, once when it starts the process: a {@link Handshake} with the Worker's envelope key.</li>
 *   <li>Dispatcher to Worker: a {@link Request} per invocation; the envelope is signed, source and input are bound to it
 *       by hash, and it carries the execution ID.</li>
 *   <li>Worker to dispatcher, zero or more times per invocation: a {@link CallLine}, answered by one {@link AnswerLine}.</li>
 *   <li>Worker to dispatcher: the invocation's reply, a JSON object with its {@code executionId}; see the Worker's
 *       {@code DispatchMain}.</li>
 * </ol>
 */
public final class WorkerDispatch {
    private WorkerDispatch() {}

    /** The first line a Worker reads: its envelope key (Base64 of {@link ExecutionEnvelope#KEY_BYTES} random bytes). */
    public record Handshake(String envelopeKey) {
        @Override public String toString() { return "WorkerDispatch.Handshake[redacted]"; }
    }

    /** {@code seed} must be null: dev seed rows are inserted by the dispatcher. */
    public record Request(String envelope, String signature, String source, String input, String seed) {
        @Override public String toString() { return "WorkerDispatch.Request[redacted]"; }
    }

    /** One guest capability call of a running invocation; {@code seq} counts from 1 per invocation. */
    public record Call(String executionId, long seq, String operation, String payload) {}

    /** The capability reply for call {@code seq} of execution {@code executionId}. */
    public record Answer(String executionId, long seq, String value) {}

    /** A Worker line that carries a {@link Call}: {@code {"call":{...}}}. */
    public record CallLine(Call call) {}

    /** A dispatcher line that carries an {@link Answer}: {@code {"answer":{...}}}. */
    public record AnswerLine(Answer answer) {}
}
