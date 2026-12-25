package io.github.loredcast.wirelessprosync;

import android.net.Uri;

import java.time.Duration;
import java.time.LocalDateTime;

import io.github.loredcast.wirelessprosync.core.Fat32;
import io.github.loredcast.wirelessprosync.core.WavFormat;

/** One recording on a transmitter. */
final class Take {
    final Card card;
    final Fat32.Entry entry;
    /** Null if the header could not be read; such a take can be copied but not played. */
    final WavFormat wav;
    /** The copy on the phone, or null. */
    volatile Uri copy;

    Take(Card card, Fat32.Entry entry, WavFormat wav) {
        this.card = card;
        this.entry = entry;
        this.wav = wav;
    }

    /** The transmitter writes the size only when a take is finished. */
    boolean recording() {
        return entry.size == 0;
    }

    /** The card stores when a take ended; people look for when it began. */
    LocalDateTime started() {
        if (entry.modified == null || entry.modified.getYear() < 2020) return null;
        return wav == null ? entry.modified : entry.modified.minus(Duration.ofMillis(wav.durationMs()));
    }

    /** Identifies this take across sessions; transmitters reuse file names after an erase. */
    String key() {
        return key(card.fs.serial, entry);
    }

    static String key(String serial, Fat32.Entry e) {
        return serial + "|" + e.name + "|" + e.size + "|" + e.modified;
    }
}
