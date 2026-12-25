package io.github.loredcast.wirelessprosync.core;

/** The few USB operations the Bulk-Only Transport needs. Transfers return bytes moved, or < 0. */
public interface BulkLink {
    int out(byte[] buf, int off, int len, int timeoutMs);

    int in(byte[] buf, int off, int len, int timeoutMs);

    void clearHalt(boolean in);

    void massStorageReset();

    /** Highest LUN number; 0 if the device does not answer. */
    int maxLun();

    boolean isClosed();
}
