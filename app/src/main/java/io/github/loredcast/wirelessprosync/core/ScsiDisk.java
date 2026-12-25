package io.github.loredcast.wirelessprosync.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One LUN of a USB mass-storage device (SCSI over Bulk-Only Transport).
 * Only commands that read are implemented.
 */
public final class ScsiDisk implements BlockDevice {
    private static final int CBW_SIGNATURE = 0x43425355;
    private static final int CSW_SIGNATURE = 0x53425355;
    private static final int TIMEOUT_MS = 5000;
    private static final int ATTEMPTS = 4;
    /** After this long there is no third attempt: the device is not going to answer. */
    private static final long PATIENCE_NS = 10_000_000_000L;
    /** Bytes per READ(10), and per bulk transfer inside it. */
    private static final int MAX_READ = 64 * 1024;
    private static final int MAX_BULK = 32 * 1024;

    private static final int SENSE_NOT_READY = 2;
    private static final int SENSE_UNIT_ATTENTION = 6;
    private static final int ASC_NO_MEDIUM = 0x3A;
    private static final int ASC_MEDIUM_CHANGED = 0x28;

    /** The LUN exists but holds no card, e.g. an empty slot of the charge case. */
    public static final class NoMediumException extends IOException {
        NoMediumException() {
            super("No medium");
        }
    }

    /** The card was taken out or swapped; what is known about its contents is void. */
    public static final class MediumChangedException extends IOException {
        MediumChangedException() {
            super("The transmitter was taken out");
        }
    }

    /** Transport failure: the command may be retried after a reset. */
    private static final class LinkException extends IOException {
        LinkException(String m) {
            super(m);
        }
    }

    private static final class CheckCondition extends IOException {
        final int key, asc;

        CheckCondition(int key, int asc) {
            super("Device reported SCSI error " + key + "/" + Integer.toHexString(asc));
            this.key = key;
            this.asc = asc;
        }
    }

    private final BulkLink link;
    private final int lun;
    private final byte[] cbw = new byte[31];
    private final byte[] csw = new byte[13];
    private int tag;
    private int blockSize;
    private long blockCount;
    private boolean ready;

    public ScsiDisk(BulkLink link, int lun) throws IOException {
        this.link = link;
        this.lun = lun;
        waitReady();
        byte[] cap = new byte[8];
        command(new byte[]{0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0}, cap, 0, 8);
        ByteBuffer b = ByteBuffer.wrap(cap);
        blockCount = (b.getInt() & 0xFFFFFFFFL) + 1;
        blockSize = b.getInt();
        if (blockSize < 512 || blockSize > 4096 || Integer.bitCount(blockSize) != 1) {
            throw new IOException("Unsupported sector size " + blockSize);
        }
        ready = true;
    }

    private ScsiDisk(int lun, BulkLink link) {
        this.link = link;
        this.lun = lun;
        ready = true;
    }

    public enum Slot {EMPTY, FILLED, CHANGED}

    /** Asks whether a slot holds a card right now. CHANGED: it was removed or swapped since the last command. */
    public static Slot probe(BulkLink link, int lun) throws IOException {
        try {
            new ScsiDisk(lun, link).command(new byte[6], null, 0, 0);
            return Slot.FILLED;
        } catch (MediumChangedException e) {
            return Slot.CHANGED;
        } catch (CheckCondition e) {
            return Slot.EMPTY;
        }
    }

    @Override
    public int blockSize() {
        return blockSize;
    }

    @Override
    public long blockCount() {
        return blockCount;
    }

    @Override
    public void read(long lba, int count, byte[] dst, int off) throws IOException {
        if (lba < 0 || count < 0 || lba + count > blockCount) {
            throw new IOException("Read outside the card");
        }
        while (count > 0) {
            int n = Math.min(count, MAX_READ / blockSize);
            byte[] cdb = ByteBuffer.allocate(10)
                    .put((byte) 0x28).put((byte) 0).putInt((int) lba)
                    .put((byte) 0).putShort((short) n).put((byte) 0).array();
            command(cdb, dst, off, n * blockSize);
            lba += n;
            count -= n;
            off += n * blockSize;
        }
    }

    private void waitReady() throws IOException {
        IOException last = null;
        for (int i = 0; i < 25; i++) {
            try {
                command(new byte[6], null, 0, 0);
                return;
            } catch (CheckCondition e) {
                if (e.key == SENSE_NOT_READY && e.asc == ASC_NO_MEDIUM) throw new NoMediumException();
                last = e;
            }
            pause(200);
        }
        throw last;
    }

    private void command(byte[] cdb, byte[] data, int off, int len) throws IOException {
        // The LUNs of a case share one pipe, and playback reads while a copy runs.
        synchronized (link) {
            commandLocked(cdb, data, off, len);
        }
    }

    private void commandLocked(byte[] cdb, byte[] data, int off, int len) throws IOException {
        long start = System.nanoTime();
        for (int attempt = 1; ; attempt++) {
            try {
                if (exchange(cdb, data, off, len)) return;
                CheckCondition e = sense();
                if (ready && (e.key == SENSE_UNIT_ATTENTION && e.asc == ASC_MEDIUM_CHANGED
                        || cdb[0] != 0 && e.key == SENSE_NOT_READY)) throw new MediumChangedException();
                if (e.key != SENSE_UNIT_ATTENTION || attempt >= ATTEMPTS) throw e;
            } catch (LinkException e) {
                if (link.isClosed() || attempt >= ATTEMPTS
                        || attempt >= 2 && System.nanoTime() - start > PATIENCE_NS) throw e;
                link.massStorageReset();
                link.clearHalt(true);
                link.clearHalt(false);
                pause(50);
            }
        }
    }

    private CheckCondition sense() throws IOException {
        byte[] s = new byte[18];
        if (!exchange(new byte[]{0x03, 0, 0, 0, 18, 0}, s, 0, -18)) return new CheckCondition(0, 0);
        return new CheckCondition(s[2] & 0x0F, s[12] & 0xFF);
    }

    /**
     * Runs one command. A negative length means "up to that many bytes": a shorter answer is fine.
     *
     * @return false if the device reported CHECK CONDITION
     */
    private boolean exchange(byte[] cdb, byte[] data, int off, int len) throws IOException {
        boolean shortOk = len < 0;
        len = Math.abs(len);
        int myTag = ++tag;
        ByteBuffer c = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN);
        c.putInt(CBW_SIGNATURE).putInt(myTag).putInt(len)
                .put((byte) (len > 0 ? 0x80 : 0)).put((byte) lun).put((byte) cdb.length);
        for (int i = 0; i < 16; i++) c.put(i < cdb.length ? cdb[i] : 0);
        if (link.out(cbw, 0, cbw.length, TIMEOUT_MS) != cbw.length) {
            throw new LinkException("Lost connection to the transmitter");
        }

        int got = 0;
        boolean early = false;
        while (got < len) {
            int want = Math.min(len - got, MAX_BULK);
            int n = link.in(data, off + got, want, TIMEOUT_MS);
            if (n < 0) {
                // A stalled data phase is legal; the status that follows says why.
                link.clearHalt(true);
                break;
            }
            if (got == 0 && n == csw.length && isStatus(data, off, myTag)) {
                // Some devices skip the data phase of a failed command and answer with the status.
                System.arraycopy(data, off, csw, 0, n);
                early = true;
                break;
            }
            got += n;
            if (n < want) break;
        }

        int n = early ? csw.length : link.in(csw, 0, csw.length, TIMEOUT_MS);
        if (n < 0) {
            link.clearHalt(true);
            n = link.in(csw, 0, csw.length, TIMEOUT_MS);
        }
        ByteBuffer s = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN);
        if (n != csw.length || s.getInt() != CSW_SIGNATURE || s.getInt() != myTag) {
            throw new LinkException("Lost connection to the transmitter");
        }
        int residue = s.getInt();
        int status = s.get();
        if (status == 1) return false;
        if (status != 0) throw new LinkException("USB phase error");
        if (!shortOk && (got != len || residue != 0)) throw new LinkException("Incomplete read");
        return true;
    }

    private static boolean isStatus(byte[] b, int off, int tag) {
        ByteBuffer s = ByteBuffer.wrap(b, off, 13).order(ByteOrder.LITTLE_ENDIAN);
        return s.getInt() == CSW_SIGNATURE && s.getInt() == tag;
    }

    private static void pause(int ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        }
    }
}
