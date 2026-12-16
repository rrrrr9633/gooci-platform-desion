package io.dsh.runtime.engine;

import java.io.IOException;
import java.io.OutputStream;

/** Guest stdout/stderr are discarded and bounded, never connected to the worker protocol. */
final class BoundedOutput extends OutputStream {
    private final int maximum;
    private int count;
    private boolean exceeded;
    BoundedOutput(int maximum) { this.maximum = maximum; }
    @Override public synchronized void write(int value) throws IOException { consume(1); }
    @Override public synchronized void write(byte[] value, int offset, int length) throws IOException { consume(length); }
    private void consume(int length) throws IOException {
        if (length > maximum - count) { exceeded = true; throw new IOException("Guest output limit exceeded"); }
        count += length;
    }
    synchronized boolean exceeded() { return exceeded; }
}
