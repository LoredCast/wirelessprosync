package io.github.loredcast.wirelessprosync.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Runs the USB, FAT32 and WAV code against a fake transmitter. card.img.gz was made with
 * mkfs.fat and mtools: 512-byte clusters, a fragmented file, long names, a folder, an open take.
 */
public class CardTest {
    private static byte[] card;

    @BeforeClass
    public static void load() throws IOException {
        try (InputStream in = new GZIPInputStream(CardTest.class.getResourceAsStream("/card.img.gz"))) {
            card = in.readAllBytes();
        }
    }

    /** A Bulk-Only Transport device that can be told to misbehave. */
    private static final class FakeTransmitter implements BulkLink {
        final byte[] disk;
        final List<Integer> opcodes = new ArrayList<>();
        int reads, failRead = -1, resets, attentions = 1;
        boolean noMedium, unplugged;
        private byte[] reply = new byte[0];
        private int at;
        private boolean stalled, statusPending;
        private byte[] status;
        private int sense;

        FakeTransmitter(byte[] disk) {
            this.disk = disk;
        }

        @Override
        public int out(byte[] b, int off, int len, int t) {
            if (unplugged || stalled) return -1;
            assertEquals(31, len);
            ByteBuffer c = ByteBuffer.wrap(b, off, len).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(0x43425355, c.getInt());
            int tag = c.getInt(), want = c.getInt();
            c.order(ByteOrder.BIG_ENDIAN);
            int op = b[off + 15] & 0xFF;
            opcodes.add(op);
            reply = new byte[0];
            at = 0;
            int result = 0;
            if (op != 0x03 && noMedium) {
                result = 1;
                sense = 0x023A;
            } else if (op != 0x03 && attentions > 0) {
                attentions--;
                result = 1;
                sense = 0x0628;
            } else if (op == 0x03) {
                reply = new byte[18];
                reply[2] = (byte) (sense >> 8);
                reply[12] = (byte) sense;
            } else if (op == 0x25) {
                reply = ByteBuffer.allocate(8).putInt(disk.length / 512 - 1).putInt(512).array();
            } else if (op == 0x28) {
                int lba = c.getInt(off + 17), n = c.getShort(off + 22) & 0xFFFF;
                assertEquals(want, n * 512);
                reply = Arrays.copyOfRange(disk, lba * 512, (lba + n) * 512);
                if (reads++ == failRead) {
                    reply = Arrays.copyOf(reply, reply.length / 2);
                    stalled = true;
                }
            }
            status = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).putInt(0x53425355)
                    .putInt(tag).putInt(want - reply.length).put((byte) result).array();
            statusPending = true;
            return len;
        }

        @Override
        public int in(byte[] b, int off, int len, int t) {
            if (unplugged) return -1;
            if (at < reply.length) {
                int n = Math.min(len, reply.length - at);
                System.arraycopy(reply, at, b, off, n);
                at += n;
                return n;
            }
            if (stalled || !statusPending) return -1;
            statusPending = false;
            System.arraycopy(status, 0, b, off, 13);
            return 13;
        }

        @Override
        public void clearHalt(boolean in) {
            stalled = false;
        }

        @Override
        public void massStorageReset() {
            resets++;
            statusPending = false;
            at = reply.length;
        }

        @Override
        public int maxLun() {
            return 0;
        }

        @Override
        public boolean isClosed() {
            return unplugged;
        }
    }

    private static String sha(Fat32 fs, Fat32.Entry e, int buf) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        Fat32.Reader r = fs.open(e);
        byte[] b = new byte[buf];
        long total = 0;
        for (int n; (n = r.read(b)) > 0; total += n) d.update(b, 0, n);
        assertEquals(e.size, total);
        StringBuilder s = new StringBuilder();
        for (byte x : d.digest()) s.append(String.format("%02x", x));
        return s.toString();
    }

    private static void checkContents(FakeTransmitter tx) throws Exception {
        Fat32 fs = new Fat32(new ScsiDisk(tx, 0));
        assertEquals("1234ABCD", fs.serial);
        List<Fat32.Entry> wavs = new ArrayList<>();
        for (Fat32.Entry e : fs.list()) if (e.name.toLowerCase().endsWith(".wav")) wavs.add(e);
        assertEquals(4, wavs.size());
        wavs.sort(Comparator.comparing(e -> e.name));
        assertEquals("00001_Interview Küche.WAV", wavs.get(0).name);
        assertEquals("00002.WAV", wavs.get(1).name);
        assertEquals("00003_Long name in a folder.wav", wavs.get(2).name);
        assertEquals(0, wavs.get(3).size);
        assertEquals(2025, wavs.get(0).modified.getYear());
        int[] ms = {200, 500, 50};
        for (int i = 0; i < 3; i++) {
            Fat32.Entry e = wavs.get(i);
            assertEquals(ms[i], WavFormat.parse(fs.open(e), e.size).durationMs());
            assertEquals(SHA[i], sha(fs, e, 256 * 1024));
            assertEquals(SHA[i], sha(fs, e, 512));
        }
    }

    private static final String[] SHA = {
            "b1bb204146bcdf03dd47520f281a921f87406f2f9778f733418647d4a7677567",
            "963f0ef55c7ef5891576043280bcdceb7e874f3f3f84773f89cdfdd7e57ce161",
            "b655d8170d60d93fd894e7212935dd9eb2b689081ece5186e7da0c7c21b40a1e"};

    @Test
    public void readsEveryRecordingExactly() throws Exception {
        checkContents(new FakeTransmitter(card));
    }

    @Test
    public void readsPartitionedCard() throws Exception {
        byte[] disk = new byte[card.length + 2048 * 512];
        System.arraycopy(card, 0, disk, 2048 * 512, card.length);
        disk[446 + 4] = 0x0C;
        disk[446 + 9] = 0x08; // start sector 2048
        disk[510] = 0x55;
        disk[511] = (byte) 0xAA;
        checkContents(new FakeTransmitter(disk));
    }

    @Test
    public void recoversFromAStallWithoutCorruptingData() throws Exception {
        for (int fail = 0; fail < 40; fail++) {
            FakeTransmitter tx = new FakeTransmitter(card);
            tx.failRead = fail;
            checkContents(tx);
            assertTrue(tx.resets > 0);
        }
    }

    @Test
    public void onlyEverSendsReadCommands() throws Exception {
        FakeTransmitter tx = new FakeTransmitter(card);
        checkContents(tx);
        // Test Unit Ready, Request Sense, Read Capacity, Read
        for (int op : tx.opcodes) assertTrue("opcode " + op, op == 0 || op == 0x03 || op == 0x25 || op == 0x28);
    }

    @Test
    public void emptySlotIsReportedAsSuch() {
        FakeTransmitter tx = new FakeTransmitter(card);
        tx.noMedium = true;
        assertThrows(ScsiDisk.NoMediumException.class, () -> new ScsiDisk(tx, 0));
    }

    @Test
    public void unpluggingFailsInsteadOfTruncating() throws Exception {
        FakeTransmitter tx = new FakeTransmitter(card);
        Fat32 fs = new Fat32(new ScsiDisk(tx, 0));
        Fat32.Reader r = fs.open(fs.list().get(0));
        r.read(new byte[512]);
        tx.unplugged = true;
        assertThrows(IOException.class, () -> r.read(new byte[512]));
    }

    @Test
    public void rejectsACardWithoutFat32() {
        assertThrows(IOException.class, () -> new Fat32(new ScsiDisk(new FakeTransmitter(new byte[1 << 20]), 0)));
    }

    @Test
    public void brokenClusterChainFails() throws Exception {
        byte[] disk = card.clone();
        Arrays.fill(disk, 32 * 512 + 40, 32 * 512 + 4096, (byte) 0); // most of the first FAT
        Fat32 fs = new Fat32(new ScsiDisk(new FakeTransmitter(disk), 0));
        assertThrows(IOException.class, () -> {
            for (Fat32.Entry e : fs.list()) fs.open(e);
        });
    }

    @Test
    public void readsFromAnyPosition() throws Exception {
        Fat32 fs = new Fat32(new ScsiDisk(new FakeTransmitter(card), 0));
        Fat32.Entry e = null;
        for (Fat32.Entry x : fs.list()) if (x.name.startsWith("00001")) e = x; // the fragmented one
        Fat32.Reader r = fs.open(e);
        byte[] whole = new byte[(int) e.size];
        assertEquals(whole.length, r.readAt(0, whole, whole.length));
        java.util.Random rnd = new java.util.Random(1);
        for (int i = 0; i < 500; i++) {
            int at = rnd.nextInt(whole.length), len = 1 + rnd.nextInt(9000);
            byte[] part = new byte[len];
            int n = r.readAt(at, part, len);
            assertEquals(Math.min(len, whole.length - at), n);
            for (int k = 0; k < n; k++) assertEquals(whole[at + k], part[k]);
        }
        assertEquals(-1, r.readAt(e.size, new byte[4], 4));
    }

    @Test
    public void swappingTheTransmitterStopsTheRead() throws Exception {
        FakeTransmitter tx = new FakeTransmitter(card);
        Fat32 fs = new Fat32(new ScsiDisk(tx, 0));
        Fat32.Reader r = fs.open(fs.list().get(0));
        r.read(new byte[512]);
        tx.attentions = 1;
        assertThrows(ScsiDisk.MediumChangedException.class, () -> r.read(new byte[512]));
    }

    @Test
    public void slotOfTheCaseFillsLater() throws Exception {
        FakeTransmitter tx = new FakeTransmitter(card);
        tx.attentions = 0;
        tx.noMedium = true;
        assertEquals(ScsiDisk.Slot.EMPTY, ScsiDisk.probe(tx, 1));
        tx.noMedium = false;
        tx.attentions = 1;
        assertEquals(ScsiDisk.Slot.CHANGED, ScsiDisk.probe(tx, 1));
        assertEquals(ScsiDisk.Slot.FILLED, ScsiDisk.probe(tx, 1));
    }

    /** Answers the erase command with the given reports, then goes silent or leaves the bus. */
    private static EraseCommand.Result erase(boolean accepts, boolean leaves, int[]... replies) throws Exception {
        java.util.Iterator<int[]> it = Arrays.asList(replies).iterator();
        return EraseCommand.run(new EraseCommand.Hid() {
            @Override
            public boolean send(byte[] r) {
                assertEquals(17, r.length);
                assertEquals("[1, 74, 1, 0]", Arrays.toString(Arrays.copyOf(r, 4)));
                return accepts;
            }

            @Override
            public int receive(byte[] b, int t) {
                if (!it.hasNext()) return -1;
                int[] r = it.next();
                for (int i = 0; i < r.length; i++) b[i] = (byte) r[i];
                return 17;
            }

            @Override
            public boolean isGone() {
                return leaves && !it.hasNext();
            }
        });
    }

    @Test
    public void eraseFollowsProgress() throws Exception {
        int[] other = {0x0b, 1, 2, 3}, start = {2, 0x4A, 0x41, 0}, half = {2, 0x4A, 0x41, 50}, end = {2, 0x4A, 0x41, 100};
        assertEquals(EraseCommand.Result.DONE, erase(true, false, other, start, half, end));
        assertEquals(EraseCommand.Result.DONE, erase(true, true, start, half));
        assertEquals(EraseCommand.Result.UNKNOWN, erase(true, true));
        assertEquals(EraseCommand.Result.REFUSED, erase(true, false, new int[]{2, 0x4A, 0x4E, 0}));
        assertEquals(EraseCommand.Result.NOT_SENT, erase(false, false));
    }

    @Test
    public void decodesSamples() throws Exception {
        byte[] b = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(0.5f).putFloat(-3f).putFloat(7f).putFloat(Float.NaN).putFloat(-0.25f).array();
        Fat32 fs = new Fat32(new ScsiDisk(new FakeTransmitter(card), 0));
        Fat32.Entry e = fs.list().get(0);
        float[] out = new float[5];
        assertEquals(5, WavFormat.parse(fs.open(e), e.size).decode(b, 20, out));
        assertEquals("[0.5, -1.0, 1.0, 0.0, -0.25]", Arrays.toString(out));
    }
}
