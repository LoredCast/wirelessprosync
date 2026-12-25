package io.github.loredcast.wirelessprosync;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.loredcast.wirelessprosync.core.Fat32;
import io.github.loredcast.wirelessprosync.core.ScsiDisk;

/** The storage of one transmitter. */
final class Card {
    final ScsiDisk disk;
    final Fat32 fs;
    final List<Take> takes = new ArrayList<>();

    Card(ScsiDisk disk, Fat32 fs) {
        this.disk = disk;
        this.fs = fs;
    }

    /** Same form as the serial number of the transmitter, e.g. 1234-ABCD. */
    String id() {
        return fs.serial.substring(0, 4) + "-" + fs.serial.substring(4);
    }

    long bytes() {
        long n = 0;
        for (Take t : takes) n += t.entry.size;
        return n;
    }

    boolean recording() {
        for (Take t : takes) if (t.recording()) return true;
        return false;
    }

    Set<String> keys() {
        Set<String> k = new HashSet<>();
        for (Take t : takes) k.add(t.key());
        return k;
    }

    /** "3 recordings, 1.2 GB" */
    String summary() {
        return takes.size() + (takes.size() == 1 ? " recording, " : " recordings, ") + Format.size(bytes());
    }
}
