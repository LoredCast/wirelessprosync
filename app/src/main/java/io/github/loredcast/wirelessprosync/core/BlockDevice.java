package io.github.loredcast.wirelessprosync.core;

import java.io.IOException;

/** Read-only sector access. There is deliberately no write method. */
public interface BlockDevice {
    int blockSize();

    long blockCount();

    void read(long lba, int count, byte[] dst, int off) throws IOException;
}
