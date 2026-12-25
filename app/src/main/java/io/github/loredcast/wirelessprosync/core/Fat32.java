package io.github.loredcast.wirelessprosync.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Minimal read-only FAT32: list the files, stream their bytes. */
public final class Fat32 {
    private static final int ATTR_VOLUME = 0x08, ATTR_DIR = 0x10, ATTR_LFN = 0x0F;
    private static final int MAX_DIR_BYTES = 65536 * 32;
    private static final int MAX_DEPTH = 6;

    public static final class Entry {
        public final String name;
        public final long size;
        /** Local time as stamped by the transmitter, or null if it is not a valid date. */
        public final LocalDateTime modified;
        final int cluster;

        Entry(String name, long size, LocalDateTime modified, int cluster) {
            this.name = name;
            this.size = size;
            this.modified = modified;
            this.cluster = cluster;
        }
    }

    private final BlockDevice dev;
    private final int blockSize;
    private final long fatStart, dataStart;
    private final int clusterSize, clusterCount, rootCluster;
    /** Volume serial as 8 hex digits; on a transmitter this equals its USB serial number. */
    public final String serial;

    private final byte[] fatWindow;
    private long fatWindowAt = -1;

    public Fat32(BlockDevice dev) throws IOException {
        this.dev = dev;
        blockSize = dev.blockSize();
        long base = 0;
        ByteBuffer b = sector(0);
        if (!isFat32(b)) {
            // Not a bare volume: look for one in the partition table.
            if (b.getShort(510) == (short) 0xAA55) {
                for (int i = 0; i < 4 && base == 0; i++) {
                    long start = b.getInt(446 + i * 16 + 8) & 0xFFFFFFFFL;
                    if (start == 0 || start >= dev.blockCount()) continue;
                    ByteBuffer p = sector(start);
                    if (isFat32(p)) {
                        base = start * blockSize;
                        b = p;
                    }
                }
            }
            if (base == 0) throw new IOException("The card has no FAT32 file system");
        }
        int bytesPerSector = b.getShort(11) & 0xFFFF;
        int sectorsPerCluster = b.get(13) & 0xFF;
        int reserved = b.getShort(14) & 0xFFFF;
        int fats = b.get(16) & 0xFF;
        long sectorsPerFat = b.getInt(36) & 0xFFFFFFFFL;
        long total = b.getInt(32) & 0xFFFFFFFFL;
        if (bytesPerSector < 512 || bytesPerSector % blockSize != 0
                || Integer.bitCount(sectorsPerCluster) != 1 || fats == 0) {
            throw new IOException("Damaged FAT32 header");
        }
        clusterSize = bytesPerSector * sectorsPerCluster;
        fatStart = base + (long) reserved * bytesPerSector;
        long dataSector = reserved + fats * sectorsPerFat;
        dataStart = base + dataSector * bytesPerSector;
        clusterCount = (int) Math.min((total - dataSector) / sectorsPerCluster,
                sectorsPerFat * bytesPerSector / 4 - 2);
        rootCluster = b.getInt(44) & 0x0FFFFFFF;
        serial = String.format(Locale.ROOT, "%08X", b.getInt(67));
        fatWindow = new byte[Math.max(32 * 1024, blockSize)];
    }

    private ByteBuffer sector(long lba) throws IOException {
        byte[] b = new byte[blockSize];
        dev.read(lba, 1, b, 0);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static boolean isFat32(ByteBuffer b) {
        return b.get(82) == 'F' && b.get(83) == 'A' && b.get(84) == 'T' && b.get(85) == '3' && b.get(86) == '2';
    }

    /** All files on the card, in directory order. */
    public List<Entry> list() throws IOException {
        List<Entry> out = new ArrayList<>();
        walk(rootCluster, out, new HashSet<>(), 0);
        return out;
    }

    private void walk(int cluster, List<Entry> out, Set<Integer> seen, int depth) throws IOException {
        if (depth > MAX_DEPTH || !seen.add(cluster)) return;
        byte[] raw = readDirectory(cluster);
        ByteBuffer d = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        String[] longParts = new String[20];
        int longCount = 0, longSum = -1;
        for (int p = 0; p + 32 <= raw.length; p += 32) {
            int first = raw[p] & 0xFF;
            if (first == 0) break;
            int attr = raw[p + 11] & 0xFF;
            if (first == 0xE5) {
                longCount = 0;
                continue;
            }
            if ((attr & 0x3F) == ATTR_LFN) {
                int seq = first & 0x1F;
                if ((first & 0x40) != 0) {
                    longCount = seq;
                    longSum = raw[p + 13] & 0xFF;
                }
                if (seq < 1 || seq > longCount || seq > 20 || (raw[p + 13] & 0xFF) != longSum) longCount = 0;
                else longParts[seq - 1] = longPart(raw, p);
                continue;
            }
            String name = null;
            if (longCount > 0 && longSum == checksum(raw, p)) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < longCount; i++) sb.append(longParts[i]);
                int nul = sb.indexOf("\0");
                name = nul >= 0 ? sb.substring(0, nul) : sb.toString();
            }
            longCount = 0;
            if ((attr & ATTR_VOLUME) != 0) continue;
            if (name == null || name.isEmpty()) name = shortName(raw, p);
            int start = ((d.getShort(p + 20) & 0xFFFF) << 16 | (d.getShort(p + 26) & 0xFFFF)) & 0x0FFFFFFF;
            if ((attr & ATTR_DIR) != 0) {
                if (!name.equals(".") && !name.equals("..") && start >= 2) walk(start, out, seen, depth + 1);
                continue;
            }
            out.add(new Entry(name, d.getInt(p + 28) & 0xFFFFFFFFL,
                    dateTime(d.getShort(p + 24) & 0xFFFF, d.getShort(p + 22) & 0xFFFF), start));
        }
    }

    private byte[] readDirectory(int cluster) throws IOException {
        List<Integer> chain = new ArrayList<>();
        for (int c = cluster; c >= 2 && c < 0x0FFFFFF7; c = next(c)) {
            if ((long) (chain.size() + 1) * clusterSize > Math.max(MAX_DIR_BYTES, clusterSize)) break;
            chain.add(c);
        }
        byte[] raw = new byte[chain.size() * clusterSize];
        for (int i = 0; i < chain.size(); i++) {
            dev.read(clusterOffset(chain.get(i)) / blockSize, clusterSize / blockSize, raw, i * clusterSize);
        }
        return raw;
    }

    private long clusterOffset(int c) throws IOException {
        if (c < 2 || c - 2 >= clusterCount) throw new IOException("Damaged file system");
        return dataStart + (long) (c - 2) * clusterSize;
    }

    private synchronized int next(int cluster) throws IOException {
        clusterOffset(cluster); // range check
        long pos = fatStart + cluster * 4L;
        long at = pos - (pos - fatStart) % fatWindow.length;
        if (at != fatWindowAt) {
            fatWindowAt = -1;
            long lba = at / blockSize;
            int n = (int) Math.min(fatWindow.length / blockSize, dev.blockCount() - lba);
            dev.read(lba, n, fatWindow, 0);
            fatWindowAt = at;
        }
        return ByteBuffer.wrap(fatWindow).order(ByteOrder.LITTLE_ENDIAN).getInt((int) (pos - at)) & 0x0FFFFFFF;
    }

    private static String longPart(byte[] r, int p) {
        byte[] s = new byte[26];
        System.arraycopy(r, p + 1, s, 0, 10);
        System.arraycopy(r, p + 14, s, 10, 12);
        System.arraycopy(r, p + 28, s, 22, 4);
        return new String(s, StandardCharsets.UTF_16LE);
    }

    private static int checksum(byte[] r, int p) {
        int sum = 0;
        for (int i = 0; i < 11; i++) sum = ((sum & 1) << 7) + (sum >> 1) + (r[p + i] & 0xFF) & 0xFF;
        return sum;
    }

    private static String shortName(byte[] r, int p) {
        String base = new String(r, p, 8, StandardCharsets.ISO_8859_1).trim();
        String ext = new String(r, p + 8, 3, StandardCharsets.ISO_8859_1).trim();
        if ((r[p + 12] & 0x08) != 0) base = base.toLowerCase(Locale.ROOT);
        if ((r[p + 12] & 0x10) != 0) ext = ext.toLowerCase(Locale.ROOT);
        return ext.isEmpty() ? base : base + "." + ext;
    }

    private static LocalDateTime dateTime(int date, int time) {
        try {
            return LocalDateTime.of(1980 + (date >> 9), date >> 5 & 15, date & 31,
                    time >> 11, time >> 5 & 63, (time & 31) * 2);
        } catch (DateTimeException e) {
            return null;
        }
    }

    public Reader open(Entry e) throws IOException {
        return new Reader(e);
    }

    /** Streams one file. Contiguous clusters are merged so that each USB command moves a lot of data. */
    public final class Reader {
        private final long size;
        /** Pairs of (byte offset on the card, length in clusters). */
        private final List<long[]> runs = new ArrayList<>();
        private long pos;

        Reader(Entry e) throws IOException {
            size = e.size;
            long need = (size + clusterSize - 1) / clusterSize;
            int c = e.cluster;
            long[] run = null;
            for (long i = 0; i < need; i++) {
                if (c >= 0x0FFFFFF7) throw new IOException("File is cut short on the card");
                long at = clusterOffset(c);
                if (run != null && run[0] + run[1] * clusterSize == at) run[1]++;
                else runs.add(run = new long[]{at, 1});
                if (i + 1 < need) c = next(c);
            }
        }

        /** Moves to a sector-aligned position. */
        public void seek(long to) {
            if (to % blockSize != 0) throw new IllegalArgumentException();
            pos = to;
        }

        /** Reads from any position; returns fewer bytes only at the end of the file, -1 past it. */
        public int readAt(long at, byte[] dst, int len) throws IOException {
            if (at >= size) return -1;
            len = (int) Math.min(len, size - at);
            int done = 0;
            while (done < len) {
                int skip = (int) ((at + done) % blockSize);
                seek(at + done - skip);
                byte[] b = new byte[(skip + len - done + blockSize - 1) / blockSize * blockSize];
                int n = Math.min(read(b) - skip, len - done);
                if (n <= 0) throw new IOException("File is cut short on the card");
                System.arraycopy(b, skip, dst, done, n);
                done += n;
            }
            return len;
        }

        /**
         * Reads the next bytes; buf.length must be a multiple of the sector size.
         *
         * @return bytes of the file placed in buf, or -1 at the end
         */
        public int read(byte[] buf) throws IOException {
            if (pos >= size) return -1;
            long skip = pos;
            for (long[] run : runs) {
                long len = run[1] * clusterSize;
                if (skip >= len) {
                    skip -= len;
                    continue;
                }
                int n = (int) Math.min(buf.length, len - skip);
                dev.read((run[0] + skip) / blockSize, n / blockSize, buf, 0);
                n = (int) Math.min(n, size - pos);
                pos += n;
                return n;
            }
            throw new IOException("File is cut short on the card");
        }
    }
}
