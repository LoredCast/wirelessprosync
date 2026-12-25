package io.github.loredcast.wirelessprosync.core;

import java.util.Arrays;

/**
 * Deletes every recording on one transmitter. The storage itself is write-protected; the transmitter
 * does this on a vendor command to its HID interface. Found by github.com/LinuxRenaissance/krode and
 * confirmed for the Wireless PRO by github.com/lgnap/rode-raconteur.
 */
public final class EraseCommand {
    public enum Result {DONE, REFUSED, NOT_SENT, UNKNOWN}

    /** The HID interface of the transmitter. */
    public interface Hid {
        /** Sends an output report, its ID being the first byte. */
        boolean send(byte[] report);

        /** Waits for an input report; returns its length or < 0. */
        int receive(byte[] buf, int timeoutMs);

        /** True once the device has left the bus. */
        boolean isGone();
    }

    private static final int REPLY = 0x02, ERASE = 0x4A, ACK = 0x41, NAK = 0x4E;
    private static final int POLL_MS = 500, IDLE_POLLS = 30;

    private EraseCommand() {
    }

    public static Result run(Hid hid) throws InterruptedException {
        byte[] cmd = new byte[17];
        cmd[0] = 0x01;
        cmd[1] = ERASE;
        cmd[2] = 0x01;
        if (!hid.send(cmd)) return Result.NOT_SENT;
        boolean progress = false;
        byte[] in = new byte[64];
        long deadline = System.nanoTime() + IDLE_POLLS * POLL_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            Arrays.fill(in, (byte) 0);
            int n = hid.receive(in, POLL_MS);
            if (n < 0) {
                // It re-enumerates when it has finished, sometimes before 100 % is read.
                if (hid.isGone()) return progress ? Result.DONE : Result.UNKNOWN;
                Thread.sleep(20);
                continue;
            }
            if (n < 4 || in[0] != REPLY || in[1] != ERASE) continue;
            if (in[2] == NAK) return Result.REFUSED;
            if (in[2] != ACK) continue;
            progress = true;
            if ((in[3] & 0xFF) >= 100) return Result.DONE; // percent, not a status code
            deadline = System.nanoTime() + IDLE_POLLS * POLL_MS * 1_000_000L;
        }
        return Result.UNKNOWN;
    }
}
