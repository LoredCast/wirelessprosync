package io.github.loredcast.wirelessprosync;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStatVfs;
import android.util.Log;

import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

import io.github.loredcast.wirelessprosync.core.EraseCommand;
import io.github.loredcast.wirelessprosync.core.Fat32;
import io.github.loredcast.wirelessprosync.core.ScsiDisk;
import io.github.loredcast.wirelessprosync.core.WavFormat;

/**
 * Finds transmitters, lists their recordings, copies and erases them. Outlives the activities.
 * Fields are read and written on the main thread; USB and file work happens on {@link #io}.
 */
final class Engine {
    enum State {
        NO_DEVICE,
        /** A transmitter is connected, but offers no storage. */
        STORAGE_OFF,
        /** The case is connected, but its storage half is not. */
        CASE_STORAGE_OFF,
        NEED_PERMISSION, LOADING,
        /** The case is connected, but no transmitter in it offers its card (yet). */
        CASE_EMPTY,
        READY, ERROR
    }

    private static final String ACTION_PERMISSION = "io.github.loredcast.wirelessprosync.USB_PERMISSION";
    private static final String TAG = "WirelessProSync";
    private static final String KEY_UNFINISHED = "unfinished";
    private static final long SPACE_MARGIN = 100L << 20;
    private static final int POLL_MS = 1000;
    /** The storage of the case connects about two seconds after the rest of it. */
    private static final int CASE_START_MS = 8000;
    private static final int MAX_HISTORY = 40;

    private static Engine instance;

    /** One card slot: the case has two, a transmitter has one. */
    private static final class Slot {
        final UsbLink link;
        final int lun;
        final boolean filled;

        Slot(UsbLink link, int lun, boolean filled) {
            this.link = link;
            this.lun = lun;
            this.filled = filled;
        }
    }

    private final Context app;
    private final UsbManager usb;
    private final SharedPreferences copied;
    private final Storage storage;
    private final int vendorId;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Set<Runnable> listeners = new HashSet<>();
    private final List<UsbLink> links = Collections.synchronizedList(new ArrayList<>());
    private final Set<String> asked = new HashSet<>();
    private final Set<String> askedToErase = new HashSet<>();
    private final Set<String> unselected = new HashSet<>();
    private List<Slot> slots = Collections.emptyList();
    /** Counts scans, so that a load that was overtaken by a newer one can tell. */
    private volatile int generation;
    private int visible;
    /** When the case was plugged in, or 0 without a case. */
    private long caseSince;
    /** What happened on USB, for bug reports. */
    private final Deque<String> history = new ArrayDeque<>();
    private final long started = SystemClock.elapsedRealtime();
    private boolean polling;

    final Settings settings;
    final Player player;
    State state = State.NO_DEVICE;
    /** Why loading failed. */
    String error;
    /** Outcome of the last copy or erase. Survives unplugging, until the user does something. */
    String message;
    boolean messageBad;
    List<Card> cards = Collections.emptyList();
    final Set<Take> selected = new HashSet<>();

    /** True while copying or erasing. */
    boolean busy;
    Take copying;
    long copyingDone, totalDone, totalSize;
    double bytesPerSecond;
    private volatile boolean cancel;

    /** The card being erased, from the user's confirmation until it is done. */
    Card erasing;

    static synchronized Engine get(Context c) {
        if (instance == null) instance = new Engine(c.getApplicationContext());
        return instance;
    }

    // Before Android 13 there is no export flag; a stray broadcast can only cause a rescan.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private Engine(Context app) {
        this.app = app;
        usb = app.getSystemService(UsbManager.class);
        copied = app.getSharedPreferences("copied", Context.MODE_PRIVATE);
        settings = new Settings(app);
        storage = new Storage(app, settings);
        player = new Player(app, this::changed);
        vendorId = app.getResources().getInteger(R.integer.usb_vendor_id);
        io.execute(this::removeUnfinishedCopy);

        IntentFilter f = new IntentFilter(ACTION_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (ACTION_PERMISSION.equals(i.getAction())) {
                    if (erasing != null && !busy) findTransmitterToErase();
                    else scan(true);
                } else if (d != null && d.getVendorId() == vendorId) {
                    note((UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction()) ? "+ " : "- ") + describe(d));
                    if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) attached(d);
                    else detached(d);
                }
            }
        };
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(r, f);
        for (UsbDevice d : usb.getDeviceList().values()) if (d.getVendorId() == vendorId) note("= " + describe(d));
    }

    /** Called by each activity while it is on screen. */
    void show(Runnable listener) {
        listeners.add(listener);
        if (visible++ == 0) {
            if (state != State.READY && state != State.LOADING) scan(true);
            poll();
        }
    }

    void hide(Runnable listener) {
        listeners.remove(listener);
        visible--;
    }

    void addListener(Runnable r) {
        listeners.add(r);
    }

    void removeListener(Runnable r) {
        listeners.remove(r);
    }

    void changed() {
        for (Runnable r : new ArrayList<>(listeners)) r.run();
    }

    // ---- Finding transmitters ----

    /** Looks at what is plugged in and reloads the list. Does nothing during a copy. */
    void scan(boolean mayAsk) {
        if (busy) return;
        boolean rodeSeen = false, caseSeen = false;
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() != vendorId) continue;
            rodeSeen = true;
            caseSeen |= UsbLink.isCaseControl(d);
        }
        if (!caseSeen) caseSince = 0;
        else if (caseSince == 0) caseSince = SystemClock.elapsedRealtime();
        List<UsbDevice> withStorage = storageDevices();
        UsbDevice locked = null;
        for (UsbDevice d : withStorage) if (locked == null && !usb.hasPermission(d)) locked = d;
        player.close();
        generation++;
        // Whatever is still being read is out of date. A device that does not answer would block for long.
        abandonLinks();
        error = null;
        cards = Collections.emptyList();
        slots = Collections.emptyList();
        selected.clear();
        if (locked != null) {
            state = State.NEED_PERMISSION;
            // Ask once per connection; after a refusal the button asks again.
            if (mayAsk && visible > 0 && asked.add(locked.getDeviceName())) askPermission(locked);
        } else if (withStorage.isEmpty()) {
            state = caseSeen ? State.CASE_STORAGE_OFF : rodeSeen ? State.STORAGE_OFF : State.NO_DEVICE;
            io.execute(this::closeLinks);
        } else {
            state = State.LOADING;
            int g = generation;
            io.execute(() -> load(withStorage, g));
        }
        note(state.toString());
        changed();
    }

    /**
     * The devices to read recordings from. With a case, only the case will do: a docked transmitter
     * can offer a storage of its own, but that one hangs or comes without a file system.
     */
    private List<UsbDevice> storageDevices() {
        List<UsbDevice> all = new ArrayList<>(), cases = new ArrayList<>();
        boolean docked = false;
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() != vendorId) continue;
            docked |= UsbLink.isCaseControl(d);
            if (UsbLink.storageInterface(d) == null) continue;
            all.add(d);
            if (UsbLink.isCaseStorage(d)) cases.add(d);
        }
        return docked || !cases.isEmpty() ? cases : all;
    }

    /** True while the storage of the case can still be expected to show up by itself. */
    boolean caseStarting() {
        return caseSince != 0 && SystemClock.elapsedRealtime() - caseSince < CASE_START_MS;
    }

    void retry() {
        asked.clear();
        message = null;
        scan(true);
    }

    private void attached(UsbDevice d) {
        // The case brings several devices that have no storage; they are of no interest while listing.
        boolean relevant = state == State.NO_DEVICE || UsbLink.isCaseControl(d);
        for (UsbDevice s : storageDevices()) relevant |= s.getDeviceName().equals(d.getDeviceName());
        // Android shows its own access dialog on plugging in; do not add a second one.
        if (!relevant || busy) return;
        if (!messageBad) message = null;
        scan(false);
    }

    private void detached(UsbDevice d) {
        asked.remove(d.getDeviceName());
        boolean ours = false;
        synchronized (links) {
            for (UsbLink l : links) {
                if (!l.deviceName.equals(d.getDeviceName())) continue;
                l.abandon();
                ours = true;
            }
        }
        if (ours || state != State.READY) scan(true);
    }

    private void askPermission(UsbDevice d) {
        Intent i = new Intent(ACTION_PERMISSION).setPackage(app.getPackageName());
        int mutable = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        usb.requestPermission(d, PendingIntent.getBroadcast(app, 0, i, mutable));
    }

    private void abandonLinks() {
        synchronized (links) {
            for (UsbLink l : links) l.abandon();
        }
    }

    private void closeLinks() {
        List<UsbLink> old;
        synchronized (links) {
            old = new ArrayList<>(links);
            links.clear();
        }
        for (UsbLink l : old) {
            l.abandon();
            l.close();
        }
    }

    /**
     * Watches the slots of the case: its cards show up a few seconds after it is plugged in, and
     * come and go as transmitters are docked, without any USB event of the case itself.
     */
    private void poll() {
        if (polling) return;
        polling = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (visible <= 0) {
                    polling = false;
                    return;
                }
                main.postDelayed(this, POLL_MS);
                if (busy) return;
                if (state == State.NO_DEVICE || state == State.STORAGE_OFF || state == State.CASE_STORAGE_OFF) {
                    if (!storageDevices().isEmpty()) scan(false);
                    else if (state == State.CASE_STORAGE_OFF) changed();
                    return;
                }
                if (state != State.READY && state != State.CASE_EMPTY) return;
                int g = generation;
                List<Slot> now = slots;
                io.execute(() -> {
                    if (!slotsChanged(now)) return;
                    main.post(() -> {
                        if (g == generation) scan(false);
                    });
                });
            }
        }, POLL_MS);
    }

    private static boolean slotsChanged(List<Slot> slots) {
        for (Slot s : slots) {
            if (s.link.isClosed()) continue;
            try {
                ScsiDisk.Slot is = ScsiDisk.probe(s.link, s.lun);
                if (s.filled ? is != ScsiDisk.Slot.FILLED : is != ScsiDisk.Slot.EMPTY) return true;
            } catch (IOException e) {
                Log.i(TAG, "Slot " + s.lun + ": " + e.getMessage());
            }
        }
        return false;
    }

    private void load(List<UsbDevice> devices, int g) {
        closeLinks();
        List<Card> found = new ArrayList<>();
        List<Slot> seen = new ArrayList<>();
        String problem = null;
        for (UsbDevice d : devices) {
            if (g != generation) return;
            try {
                UsbLink link = new UsbLink(usb, d);
                links.add(link);
                // A scan that started in between has not seen this link.
                if (g != generation) link.abandon();
                int last = Math.max(link.maxLun(), UsbLink.isCaseStorage(d) ? 1 : 0);
                for (int lun = 0; lun <= last; lun++) {
                    try {
                        Card c = readSlot(link, lun);
                        seen.add(new Slot(link, lun, c != null));
                        if (c != null) found.add(c);
                    } catch (IOException e) {
                        Log.w(TAG, "Slot " + lun, e);
                        seen.add(new Slot(link, lun, true));
                        problem = e.getMessage();
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Cannot read " + d.getDeviceName(), e);
                problem = e.getMessage();
            }
        }
        String p = problem;
        main.post(() -> {
            if (g != generation) return;
            cards = found;
            slots = seen;
            for (Card c : found) {
                for (Take t : c.takes) {
                    if (settings.selectNew() && !t.recording() && t.copy == null
                            && !unselected.contains(t.key())) selected.add(t);
                }
            }
            state = !found.isEmpty() ? State.READY : p != null ? State.ERROR : State.CASE_EMPTY;
            error = p;
            note(state + ", slots " + seen.size() + ", cards " + found.size() + (p == null ? "" : ", " + p));
            changed();
        });
    }

    /** @return null if the slot is empty */
    private Card readSlot(UsbLink link, int lun) throws IOException {
        long start = SystemClock.elapsedRealtime();
        for (int attempt = 1; ; attempt++) {
            try {
                return readCard(new ScsiDisk(link, lun));
            } catch (ScsiDisk.NoMediumException e) {
                return null;
            } catch (IOException e) {
                // A card that was docked just now can fail the first reads.
                if (link.isClosed() || attempt >= 3 || SystemClock.elapsedRealtime() - start > 10_000) throw e;
                Log.i(TAG, "Slot " + lun + ", attempt " + attempt + ": " + e.getMessage());
                SystemClock.sleep(700);
            }
        }
    }

    private Card readCard(ScsiDisk disk) throws IOException {
        Card card = new Card(disk, new Fat32(disk));
        for (Fat32.Entry e : recordings(card.fs)) {
            WavFormat wav = null;
            if (e.size > 0) {
                try {
                    wav = WavFormat.parse(card.fs.open(e), e.size);
                } catch (ScsiDisk.MediumChangedException x) {
                    throw x;
                } catch (IOException x) {
                    Log.w(TAG, "No header for " + e.name, x);
                }
            }
            Take t = new Take(card, e, wav);
            t.copy = findCopy(t);
            card.takes.add(t);
        }
        // Newest first. Directory order will not do: FAT reuses the slots of erased files.
        card.takes.sort(Comparator.comparing((Take t) -> t.entry.modified,
                Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(t -> t.entry.name).reversed());
        return card;
    }

    private static List<Fat32.Entry> recordings(Fat32 fs) throws IOException {
        List<Fat32.Entry> l = fs.list();
        l.removeIf(e -> !e.name.toLowerCase(Locale.ROOT).endsWith(".wav") || e.name.startsWith("._"));
        return l;
    }

    void select(Take t, boolean on) {
        if (t.recording()) return;
        if (on) {
            selected.add(t);
            unselected.remove(t.key());
        } else {
            selected.remove(t);
            unselected.add(t.key());
        }
    }

    private void say(String text, boolean bad) {
        message = text;
        messageBad = bad;
    }

    /** What the phone sees, for bug reports. Contains no serial numbers or file names. */
    String report() {
        StringBuilder s = new StringBuilder("Wireless PRO Sync ").append(version()).append("\n")
                .append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE)
                .append("\nState: ").append(state).append(", transmitters: ").append(cards.size());
        if (error != null) s.append("\nError: ").append(error);
        if (message != null && messageBad) s.append("\nMessage: ").append(message);
        s.append("\nUSB devices:");
        for (UsbDevice d : usb.getDeviceList().values()) {
            s.append("\n  ").append(describe(d)).append(", ").append(d.getProductName())
                    .append(usb.hasPermission(d) ? ", access" : ", no access");
        }
        for (Slot l : slots) s.append("\nSlot ").append(l.lun).append(l.filled ? ": card" : ": empty");
        s.append("\nHistory:");
        for (String h : history) s.append("\n  ").append(h);
        return s.append("\n  ").append(clock()).append(" report").toString();
    }

    private static String describe(UsbDevice d) {
        StringBuilder s = new StringBuilder(
                String.format(Locale.ROOT, "%04x:%04x", d.getVendorId(), d.getProductId()));
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            s.append(' ').append(d.getInterface(i).getInterfaceClass())
                    .append('/').append(d.getInterface(i).getInterfaceSubclass());
        }
        return s.toString();
    }

    private void note(String event) {
        String last = history.peekLast();
        if (last != null && last.endsWith(" " + event)) return;
        if (history.size() >= MAX_HISTORY) history.removeFirst();
        history.addLast(clock() + " " + event);
    }

    /** Seconds since the app started. */
    private String clock() {
        return String.format(Locale.ROOT, "%.1f", (SystemClock.elapsedRealtime() - started) / 1000.0);
    }

    String version() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    // ---- Copying ----

    /** Copies the selected takes that are not on the phone yet. Call from the foreground. */
    void copySelected() {
        if (busy || erasing != null || state != State.READY) return;
        List<Take> todo = new ArrayList<>();
        long bytes = 0;
        for (Card c : cards) {
            for (Take t : c.takes) {
                if (!selected.contains(t) || t.copy != null || t.recording()) continue;
                todo.add(t);
                bytes += t.entry.size;
            }
        }
        if (todo.isEmpty()) return;
        if (settings.folder() == null) {
            long free = new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes();
            if (free < bytes + SPACE_MARGIN) {
                say("Not enough space: " + Format.size(bytes) + " needed, " + Format.size(free) + " free", true);
                changed();
                return;
            }
        }
        busy = true;
        cancel = false;
        message = null;
        totalSize = bytes;
        totalDone = copyingDone = 0;
        bytesPerSecond = 0;
        copying = todo.get(0);
        app.startForegroundService(new Intent(app, CopyService.class));
        io.execute(() -> copyAll(todo));
        changed();
    }

    void cancelCopy() {
        cancel = true;
    }

    private void copyAll(List<Take> todo) {
        String problem = null;
        Set<Take> done = new HashSet<>();
        for (Take t : todo) {
            if (cancel) break;
            try {
                if (!copy(t)) break;
                done.add(t);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Copy of " + t.entry.name, e);
                problem = "Stopped at " + t.entry.name + ": " + e.getMessage();
                break;
            }
        }
        String p = problem;
        main.post(() -> {
            busy = false;
            copying = null;
            // What was just copied stays selected, ready to be shared.
            if (done.size() == todo.size()) selected.retainAll(done);
            else selected.removeAll(done);
            if (p != null) say(p, true);
            app.stopService(new Intent(app, CopyService.class));
            boolean gone = false;
            synchronized (links) {
                for (UsbLink l : links) gone |= l.isClosed();
            }
            if (gone) scan(true);
            changed();
        });
    }

    /** @return false if cancelled */
    private boolean copy(Take t) throws IOException {
        post(t, 0, 0);
        Uri uri = storage.create(t);
        copied.edit().putString(KEY_UNFINISHED, uri.toString()).commit();
        boolean ok = false;
        try {
            ok = stream(t, uri);
            if (ok) {
                storage.publish(uri);
                copied.edit().putString(t.key(), uri.toString()).remove(KEY_UNFINISHED).commit();
                t.copy = uri;
            }
            return ok;
        } finally {
            if (!ok) removeUnfinishedCopy();
        }
    }

    private boolean stream(Take t, Uri uri) throws IOException {
        long size = t.entry.size, done = 0;
        byte[] buf = new byte[256 * 1024];
        long tick = SystemClock.elapsedRealtime(), sinceTick = 0;
        Fat32.Reader r = t.card.fs.open(t.entry);
        try (ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(uri, "w")) {
            if (fd == null) throw new IOException("Could not write the file");
            checkSpace(fd, size);
            FileOutputStream out = new FileOutputStream(fd.getFileDescriptor());
            for (int n; (n = r.read(buf)) > 0; ) {
                if (cancel) return false;
                out.write(buf, 0, n);
                done += n;
                sinceTick += n;
                long now = SystemClock.elapsedRealtime();
                if (now - tick >= 300) {
                    post(t, done, sinceTick * 1000.0 / (now - tick));
                    tick = now;
                    sinceTick = 0;
                }
            }
            try {
                fd.getFileDescriptor().sync();
            } catch (IOException e) {
                // Folders of cloud apps hand out pipes, which cannot be synced.
                Log.i(TAG, "No sync: " + e.getMessage());
            }
            long written = fd.getStatSize();
            if (done != size || written >= 0 && written != size) throw new IOException("Copy is incomplete");
        }
        post(t, size, 0);
        return true;
    }

    private static void checkSpace(ParcelFileDescriptor fd, long size) throws IOException {
        long free;
        try {
            StructStatVfs s = Os.fstatvfs(fd.getFileDescriptor());
            free = s.f_bavail * s.f_frsize;
            if (s.f_blocks == 0) return; // not a real disk
        } catch (ErrnoException e) {
            return;
        }
        if (free < size) throw new IOException("Not enough space, " + Format.size(free) + " free");
    }

    private void post(Take t, long done, double speed) {
        main.post(() -> {
            if (!busy) return;
            if (copying == t) totalDone += done - copyingDone;
            copying = t;
            copyingDone = done;
            if (speed > 0) bytesPerSecond = bytesPerSecond == 0 ? speed : bytesPerSecond * 0.8 + speed * 0.2;
            changed();
        });
    }

    /** Deletes the partial file of a copy that failed or was killed. */
    private void removeUnfinishedCopy() {
        String s = copied.getString(KEY_UNFINISHED, null);
        if (s == null) return;
        try {
            storage.delete(Uri.parse(s));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not remove " + s, e);
        }
        copied.edit().remove(KEY_UNFINISHED).commit();
    }

    private Uri findCopy(Take t) {
        String s = copied.getString(t.key(), null);
        if (s == null) return null;
        Uri uri = Uri.parse(s);
        return storage.size(uri) == t.entry.size ? uri : null;
    }

    // ---- Erasing ----

    /** Looks again which recordings are really on the phone, and reports how many are not. */
    void countUncopied(Card c, IntConsumer result) {
        io.execute(() -> {
            int missing = 0;
            for (Take t : c.takes) {
                t.copy = findCopy(t);
                if (t.copy == null) missing++;
            }
            int n = missing;
            main.post(() -> {
                changed();
                result.accept(n);
            });
        });
    }

    /** Erases a transmitter. The user has confirmed exactly the list in c. */
    void erase(Card c) {
        if (busy || erasing != null) return;
        if (!cards.contains(c)) {
            say("Not erased: the transmitter was reconnected. Try again.", true);
            changed();
            return;
        }
        message = null;
        erasing = c;
        player.close();
        askedToErase.clear();
        findTransmitterToErase();
    }

    /**
     * Finds the control channel that belongs to the card. Only the serial number tells two
     * transmitters apart, and Android reveals it only after the user has allowed access.
     */
    private void findTransmitterToErase() {
        UsbDevice locked = null, refused = null;
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() != vendorId || !HidLink.isTransmitter(d)) continue;
            if (!usb.hasPermission(d)) {
                if (askedToErase.contains(d.getDeviceName())) refused = d;
                else locked = d;
            } else if (erasing.fs.serial.equalsIgnoreCase(d.getSerialNumber())) {
                Card c = erasing;
                busy = true;
                changed();
                io.execute(() -> eraseNow(c, d));
                return;
            }
        }
        if (locked != null) {
            askedToErase.add(locked.getDeviceName());
            askPermission(locked);
        } else {
            erasing = null;
            say(refused != null ? "Not erased: access to the transmitter was not allowed."
                    : "Not erased: transmitter not found. Reconnect it and try again.", true);
        }
        changed();
    }

    private void eraseNow(Card c, UsbDevice d) {
        String text;
        boolean bad = true;
        try {
            // The list the user agreed to must still be what is on the card.
            Fat32 now = new Fat32(c.disk);
            Set<String> keys = new HashSet<>();
            for (Fat32.Entry e : recordings(now)) keys.add(Take.key(now.serial, e));
            if (!now.serial.equals(c.fs.serial) || !keys.equals(c.keys())) {
                text = "Not erased: the recordings have changed. Check the list again.";
            } else {
                EraseCommand.Result r;
                try (HidLink hid = new HidLink(usb, d)) {
                    r = EraseCommand.run(hid);
                }
                Log.i(TAG, "Erase " + c.id() + ": " + r);
                switch (r) {
                    case DONE:
                        text = "Transmitter " + c.id() + " erased";
                        bad = false;
                        break;
                    case REFUSED:
                        text = "The transmitter refused to erase. Is it recording?";
                        break;
                    case NOT_SENT:
                        text = "Not erased: the transmitter did not accept the command.";
                        break;
                    default:
                        text = "The transmitter did not confirm the erase. Check the list.";
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Erase", e);
            text = "Not erased: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            text = "The erase was interrupted. Check the list.";
        }
        String t = text;
        boolean b = bad;
        // The transmitter re-enumerates after an erase; give it time before looking again.
        main.postDelayed(() -> {
            busy = false;
            erasing = null;
            say(t, b);
            scan(true);
        }, bad ? 0 : 2500);
    }
}
