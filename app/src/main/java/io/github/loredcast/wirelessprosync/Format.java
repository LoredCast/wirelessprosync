package io.github.loredcast.wirelessprosync;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class Format {
    private Format() {
    }

    static String size(long b) {
        if (b >= 1_000_000_000) return String.format(Locale.getDefault(), "%.1f GB", b / 1e9);
        if (b >= 1_000_000) return String.format(Locale.getDefault(), "%.0f MB", b / 1e6);
        return String.format(Locale.getDefault(), "%.0f kB", Math.ceil(b / 1e3));
    }

    static String duration(long ms) {
        long s = Math.max(0, ms + 500) / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    static String when(LocalDateTime t) {
        String time = t.format(DateTimeFormatter.ofPattern("HH:mm"));
        LocalDate today = LocalDate.now(), day = t.toLocalDate();
        if (day.equals(today)) return "Today " + time;
        if (day.equals(today.minusDays(1))) return "Yesterday " + time;
        String p = day.getYear() == today.getYear() ? "d MMM" : "d MMM yyyy";
        return t.format(DateTimeFormatter.ofPattern(p)) + ", " + time;
    }

    /** "12 MB/s, 3 min left" */
    static String speed(Engine e) {
        if (e.bytesPerSecond <= 0) return "";
        long s = (long) ((e.totalSize - e.totalDone) / e.bytesPerSecond);
        String left = s >= 5400 ? String.format(Locale.getDefault(), "%.1f h left", s / 3600.0)
                : s >= 60 ? (s + 59) / 60 + " min left" : Math.max(1, s) + " s left";
        return String.format(Locale.getDefault(), "%.1f MB/s, %s", e.bytesPerSecond / 1e6, left);
    }
}
