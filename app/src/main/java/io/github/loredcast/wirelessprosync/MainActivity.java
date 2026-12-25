package io.github.loredcast.wirelessprosync;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.usb.UsbManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** The main screen: a list of recordings, a player, and one button. */
public final class MainActivity extends Activity {
    /** Keeps date, length and size apart. */
    private static final String GAP = "\u2003";

    private Engine engine;
    private Player player;
    private final List<Object> rows = new ArrayList<>(); // Card or Take
    private final Rows adapter = new Rows();
    private ListView list;
    private LinearLayout empty, footer, playerPanel;
    private TextView emptyTitle, emptyText, status, button, playerName, playerTime;
    private ImageButton playPause;
    private WaveBar wave;
    private ProgressLine progress;
    private boolean scrubbing;
    private final Runnable onChange = this::render, onTick = this::tick;

    /** Headphones were pulled out: do not carry on through the speaker. */
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            player.pause();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        engine = Engine.get(this);
        player = engine.player;
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        buildUi();
    }

    @Override
    protected void onStart() {
        super.onStart();
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        engine.show(onChange);
        render();
    }

    @Override
    protected void onStop() {
        player.pause();
        wave.removeCallbacks(onTick);
        engine.hide(onChange);
        unregisterReceiver(noisy);
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        // Launched by plugging in: Android has granted access to the device by now.
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) engine.scan(true);
    }

    // ---- Layout ----

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void buildUi() {
        LinearLayout root = Ui.screen(this);

        LinearLayout bar = Ui.titleBar(this, getString(R.string.app_name));
        bar.setPadding(dp(20), dp(8), dp(8), 0);
        bar.addView(Ui.icon(this, R.drawable.ic_settings, "Settings",
                v -> startActivity(new Intent(this, SettingsActivity.class))));
        root.addView(bar);

        FrameLayout body = new FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(adapter);
        list.setSelector(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new ColorDrawable(Ui.WHITE)));
        list.setOnItemClickListener((p, v, pos, id) -> tap((Take) rows.get(pos)));
        body.addView(list);

        empty = Ui.column(this);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(36), 0, dp(36), dp(48));
        emptyTitle = Ui.text(this, 20, Ui.TEXT);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyText = Ui.text(this, 15, Ui.DIM);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(0, 1.25f);
        emptyText.setPadding(0, dp(10), 0, 0);
        empty.addView(emptyTitle);
        empty.addView(emptyText);
        body.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        buildPlayer();
        root.addView(playerPanel);

        footer = Ui.column(this);
        footer.setPadding(dp(20), dp(10), dp(20), dp(16));
        progress = new ProgressLine(this);
        footer.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        status = Ui.text(this, 14, Ui.DIM);
        status.setPadding(0, dp(8), 0, dp(10));
        footer.addView(status);
        button = Ui.text(this, 16, Ui.BLACK);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Ui.medium());
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(v, n);
                n.setClassName("android.widget.Button");
            }
        });
        button.setOnClickListener(v -> press());
        footer.addView(button, new LinearLayout.LayoutParams(-1, dp(52)));
        root.addView(footer);
        setContentView(root);
    }

    private void buildPlayer() {
        playerPanel = Ui.column(this);
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        playerPanel.addView(line, new LinearLayout.LayoutParams(-1, 1));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(20), dp(4), dp(8), 0);
        LinearLayout names = Ui.column(this);
        playerName = Ui.text(this, 15, Ui.TEXT);
        playerName.setSingleLine();
        playerName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        playerTime = Ui.text(this, 13, Ui.DIM);
        playerTime.setFontFeatureSettings("tnum");
        names.addView(playerName);
        names.addView(playerTime);
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        playPause = Ui.icon(this, R.drawable.ic_pause, "Pause", v -> player.toggle());
        top.addView(playPause);
        top.addView(Ui.icon(this, R.drawable.ic_close, "Close player", v -> player.close()));
        playerPanel.addView(top);

        wave = new WaveBar(this);
        wave.setContentDescription("Position in the recording");
        wave.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean byUser) {
                if (!byUser) return;
                showTime(p);
                if (!scrubbing) player.seekMs(p); // moved with the keyboard or TalkBack
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                scrubbing = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                scrubbing = false;
                player.seekMs(s.getProgress());
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.setMargins(dp(20), dp(4), dp(20), dp(6));
        playerPanel.addView(wave, lp);
    }

    private void styleButton(String label, boolean filled, boolean enabled) {
        button.setText(label);
        button.setEnabled(enabled);
        button.setTextColor(!enabled ? Ui.OFF : filled ? Ui.BLACK : Ui.WHITE);
        button.setBackground(filled && enabled ? Ui.pill(this, Ui.WHITE, 0)
                : Ui.pill(this, 0, enabled ? Ui.WHITE : Ui.LINE));
    }

    // ---- State to screen ----

    private void render() {
        rows.clear();
        for (Card c : engine.cards) {
            rows.add(c);
            rows.addAll(c.takes);
        }
        adapter.notifyDataSetChanged();
        list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        renderPlayer();

        boolean action = false; // whether there is something to press
        switch (engine.state) {
            case NO_DEVICE:
                message("Plug in a transmitter",
                        "Connect it, or the charge case with the transmitters inside, to the phone with a USB-C cable.");
                break;
            case STORAGE_OFF:
                message("Storage is off",
                        "The transmitter is connected but does not show its recordings. Turn it on, or "
                                + "unplug it and plug it in again.");
                styleButton("Try again", false, true);
                action = true;
                break;
            case CASE_STORAGE_OFF:
                if (engine.caseStarting()) {
                    message("Connecting to the case…", "");
                    break;
                }
                message("The case's storage is missing",
                        "The phone sees the case, but not the storage in it. Unplug it and plug it in again, "
                                + "try the plug the other way round or another cable. "
                                + "Connecting a transmitter without the case works too.");
                break;
            case NEED_PERMISSION:
                message("Allow USB access", "Android asks once before an app may read the recordings.");
                styleButton("Allow access", true, true);
                action = true;
                break;
            case LOADING:
                message("Reading recordings…", "");
                break;
            case CASE_EMPTY:
                message("Waiting for a transmitter…",
                        "The case is connected, and transmitters appear after a few seconds. If not, check that "
                                + "the receiver is not in a transmitter's slot, then take the transmitters out "
                                + "and put them back in.");
                break;
            case ERROR:
                message("Could not read the recordings", engine.error);
                styleButton("Try again", false, true);
                action = true;
                break;
            case READY:
                footer.setVisibility(View.VISIBLE);
                button.setVisibility(View.VISIBLE);
                status.setVisibility(View.VISIBLE);
                renderReady();
                return;
        }
        progress.setVisibility(View.GONE);
        button.setVisibility(action ? View.VISIBLE : View.GONE);
        // For instance why a copy was cut off by unplugging.
        status.setVisibility(engine.message != null ? View.VISIBLE : View.GONE);
        status.setText(engine.message);
        status.setTextColor(engine.messageBad ? Ui.BAD : Ui.TEXT);
        footer.setVisibility(action || engine.message != null ? View.VISIBLE : View.GONE);
    }

    private void message(String title, String text) {
        emptyTitle.setText(title);
        emptyText.setText(text);
    }

    private void renderReady() {
        boolean copying = engine.busy && engine.copying != null;
        progress.setVisibility(copying ? View.VISIBLE : View.INVISIBLE);
        status.setTextColor(Ui.DIM);
        if (engine.erasing != null) {
            status.setText("Keep the transmitter connected");
            styleButton("Erasing " + engine.erasing.id() + "…", false, false);
            return;
        }
        if (copying) {
            progress.set(engine.totalSize == 0 ? 0 : (float) ((double) engine.totalDone / engine.totalSize));
            String s = Format.size(engine.totalDone) + " of " + Format.size(engine.totalSize);
            String v = Format.speed(engine);
            status.setText(v.isEmpty() ? s : s + ", " + v);
            styleButton("Stop", false, true);
            return;
        }
        int fresh = 0, copies = 0, takes = 0;
        long bytes = 0;
        for (Card c : engine.cards) {
            for (Take t : c.takes) {
                takes++;
                if (!engine.selected.contains(t)) continue;
                if (t.copy != null) copies++;
                else {
                    fresh++;
                    bytes += t.entry.size;
                }
            }
        }
        String folder = engine.settings.folderName();
        if (fresh > 0) {
            status.setText(Format.size(bytes) + " to " + folder);
            styleButton("Copy " + fresh + (fresh == 1 ? " recording" : " recordings"), true, true);
        } else if (copies > 0) {
            status.setText(copies == 1 ? "On the phone" : "All on the phone");
            styleButton("Share " + copies + (copies == 1 ? " recording" : " recordings"), true, true);
        } else {
            status.setText(takes == 0 ? "" : "Tap recordings to select them");
            styleButton(takes == 0 ? "No recordings" : "Nothing selected", false, false);
        }
        String problem = player.error != null ? player.error : engine.message != null ? engine.message : engine.error;
        if (problem != null) {
            status.setText(problem);
            boolean bad = player.error != null || engine.message == null || engine.messageBad;
            status.setTextColor(bad ? Ui.BAD : Ui.TEXT);
        }
    }

    private void renderPlayer() {
        Take t = player.take();
        playerPanel.setVisibility(t == null ? View.GONE : View.VISIBLE);
        wave.removeCallbacks(onTick);
        if (t == null) {
            scrubbing = false;
            return;
        }
        playerName.setText(t.entry.name);
        wave.setMax((int) t.wav.durationMs());
        wave.setKeyProgressIncrement(5000);
        playPause.setImageResource(player.playing() ? R.drawable.ic_pause : R.drawable.ic_play);
        playPause.setContentDescription(player.playing() ? "Pause" : "Play");
        tick();
    }

    /** Moves the playhead. Also runs for a moment while paused, until the waveform is complete. */
    private void tick() {
        wave.removeCallbacks(onTick);
        Take t = player.take();
        if (t == null) return;
        wave.setPeaks(player.peaks());
        if (!scrubbing) {
            wave.setProgress((int) player.positionMs());
            showTime(player.positionMs());
        }
        wave.postDelayed(onTick, player.playing() ? 60 : 300);
    }

    private void showTime(long ms) {
        Take t = player.take();
        if (t != null) playerTime.setText(Format.duration(ms) + " / " + Format.duration(t.wav.durationMs()));
    }

    // ---- Input ----

    private void tap(Take t) {
        if (engine.busy) return;
        engine.error = engine.message = player.error = null;
        engine.select(t, !engine.selected.contains(t));
        render();
    }

    private boolean allSelected(Card c) {
        for (Take t : c.takes) if (!t.recording() && !engine.selected.contains(t)) return false;
        return true;
    }

    private void selectAll(Card c) {
        if (engine.busy) return;
        engine.error = engine.message = player.error = null;
        boolean on = !allSelected(c);
        for (Take t : c.takes) engine.select(t, on);
        render();
    }

    private void listen(Take t) {
        player.error = null;
        if (player.take() == t) player.toggle();
        else player.open(t);
    }

    private void press() {
        if (engine.busy) {
            engine.cancelCopy();
        } else if (engine.state != Engine.State.READY) {
            engine.retry();
        } else {
            ArrayList<Uri> copies = new ArrayList<>();
            boolean fresh = false;
            for (Take t : engine.selected) {
                if (t.copy == null) fresh = true;
                else copies.add(t.copy);
            }
            if (fresh) {
                if (Build.VERSION.SDK_INT >= 33) {
                    // Only for the progress notification; copying works without it.
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 0);
                }
                engine.copySelected();
            } else if (!copies.isEmpty()) {
                share(copies);
            }
        }
    }

    private void share(ArrayList<Uri> uris) {
        Intent i;
        if (uris.size() == 1) {
            i = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            i = new Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        ClipData clip = ClipData.newRawUri(null, uris.get(0));
        for (int k = 1; k < uris.size(); k++) clip.addItem(new ClipData.Item(uris.get(k)));
        i.setClipData(clip);
        i.setType("audio/x-wav").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, null));
    }

    // ---- List ----

    private final class Rows extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int i) {
            return rows.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int i) {
            return rows.get(i) instanceof Card ? 0 : 1;
        }

        @Override
        public boolean isEnabled(int i) {
            Object o = rows.get(i);
            return o instanceof Take && !((Take) o).recording();
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Object o = rows.get(i);
            if (o instanceof Card) {
                CardRow r = v != null ? (CardRow) v : new CardRow();
                r.bind((Card) o);
                return r;
            }
            TakeRow r = v != null ? (TakeRow) v : new TakeRow();
            r.bind((Take) o);
            return r;
        }
    }

    /** Names a transmitter and selects or deselects all of its recordings. */
    private final class CardRow extends LinearLayout {
        private Card card;
        final TextView name = Ui.text(getContext(), 14, Ui.TEXT), detail = Ui.text(getContext(), 13, Ui.DIM),
                all = Ui.text(getContext(), 14, Ui.WHITE);

        CardRow() {
            super(MainActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(20), dp(16), dp(20), dp(8));
            LinearLayout mid = Ui.column(getContext());
            name.setTypeface(Ui.medium());
            mid.addView(name);
            mid.addView(detail);
            addView(mid, new LayoutParams(0, -2, 1));
            all.setTypeface(Ui.medium());
            all.setGravity(Gravity.CENTER);
            all.setPadding(dp(16), 0, dp(16), 0);
            all.setBackground(Ui.pill(getContext(), 0, Ui.OFF));
            all.setOnClickListener(v -> selectAll(card));
            all.setFocusable(false);
            addView(all, new LayoutParams(-2, dp(40)));
        }

        void bind(Card c) {
            card = c;
            name.setText("Transmitter " + c.id());
            detail.setText(c.summary());
            boolean any = false;
            for (Take t : c.takes) any |= !t.recording();
            all.setVisibility(any ? VISIBLE : INVISIBLE);
            all.setText(allSelected(c) ? "Deselect all" : "Select all");
            all.setEnabled(!engine.busy);
            all.setAlpha(engine.busy ? 0.4f : 1);
        }
    }

    private final class TakeRow extends LinearLayout {
        private Take take;
        final CheckMark check = new CheckMark(getContext());
        final TextView name = Ui.text(getContext(), 16, Ui.TEXT), detail = Ui.text(getContext(), 13, Ui.DIM),
                side = Ui.text(getContext(), 13, Ui.DIM);
        final ImageButton play = Ui.icon(getContext(), R.drawable.ic_play, "Play", v -> listen(take));

        TakeRow() {
            super(MainActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(20), dp(8), dp(8), dp(8));
            setMinimumHeight(dp(64));
            addView(check, new LayoutParams(dp(22), dp(22)));
            LinearLayout mid = Ui.column(getContext());
            mid.setPadding(dp(16), 0, dp(12), 0);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            mid.addView(name);
            mid.addView(detail);
            addView(mid, new LayoutParams(0, -2, 1));
            addView(side);
            addView(play, new LayoutParams(dp(48), dp(48)));
        }

        void bind(Take t) {
            take = t;
            boolean on = engine.selected.contains(t), now = engine.busy && engine.copying == t;
            check.set(on, !t.recording());
            name.setText(t.entry.name);
            name.setTextColor(t.recording() ? Ui.DIM : Ui.TEXT);
            LocalDateTime s = t.started();
            String d = s == null ? "" : Format.when(s);
            if (t.wav != null) d += (d.isEmpty() ? "" : GAP) + Format.duration(t.wav.durationMs());
            if (!t.recording()) d += (d.isEmpty() ? "" : GAP) + Format.size(t.entry.size);
            detail.setText(t.recording() ? "Still recording. Stop it, then reconnect." : d);
            side.setText(now ? engine.copyingDone * 100 / t.entry.size + " %" : t.copy != null ? "On phone" : "");
            side.setTextColor(now ? Ui.WHITE : Ui.DIM);
            boolean playing = player.take() == t && player.playing();
            play.setVisibility(t.wav == null ? INVISIBLE : VISIBLE);
            play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            play.setContentDescription((playing ? "Pause " : "Play ") + t.entry.name);
            setContentDescription(name.getText() + ", " + detail.getText() + (side.length() > 0 ? ", " + side.getText() : "")
                    + (on ? ", selected" : ""));
        }
    }
}
