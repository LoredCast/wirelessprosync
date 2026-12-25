package io.github.loredcast.wirelessprosync;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.Consumer;

/** Where and how to copy, and erasing transmitters. */
public final class SettingsActivity extends Activity {
    private static final int PICK_FOLDER = 1;
    private static final String HOME = "https://github.com/LoredCast/wirelessprosync/releases";

    private Engine engine;
    private Settings settings;
    private LinearLayout page;
    private final Runnable onChange = this::render;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        engine = Engine.get(this);
        settings = engine.settings;
        LinearLayout root = Ui.screen(this);
        LinearLayout bar = Ui.titleBar(this, "Settings");
        bar.setPadding(dp(8), dp(8), dp(20), 0);
        bar.addView(Ui.icon(this, R.drawable.ic_back, "Back", v -> finish()), 0);
        root.addView(bar);
        ScrollView scroll = new ScrollView(this);
        page = Ui.column(this);
        page.setPadding(0, 0, 0, dp(24));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        engine.show(onChange);
        render();
    }

    @Override
    protected void onStop() {
        engine.hide(onChange);
        super.onStop();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void render() {
        page.removeAllViews();
        header("Copying");
        row("Copy to", settings.folderName(), Ui.TEXT, v -> pickFolder());
        if (settings.folder() != null) {
            row("Use the default folder", settings.defaultFolder(), Ui.TEXT, v -> {
                settings.setFolder(null);
                render();
            });
        }
        toggle("Folder per transmitter", "Keeps recordings with the same number apart",
                settings.folderPerTransmitter(), settings::setFolderPerTransmitter);
        toggle("Date in file name", "2026-01-31_14-05_00001_Wireless_PRO.WAV",
                settings.dateInName(), settings::setDateInName);
        toggle("Select new recordings", "Ready to copy as soon as you plug in",
                settings.selectNew(), settings::setSelectNew);

        header("Erase");
        if (engine.message != null) {
            TextView t = Ui.text(this, 14, engine.messageBad ? Ui.BAD : Ui.TEXT);
            t.setText(engine.message);
            t.setPadding(dp(20), dp(4), dp(20), dp(8));
            page.addView(t);
        }
        if (engine.cards.isEmpty()) {
            row("No transmitter", engine.state == Engine.State.LOADING ? "Reading recordings…"
                    : "Connect one to erase its recordings", Ui.DIM, null);
        }
        for (Card c : engine.cards) {
            boolean now = engine.erasing == c;
            String detail = now ? "Erasing…" : c.takes.isEmpty() ? "Empty"
                    : c.recording() ? c.summary() + ", recording now" : c.summary();
            boolean can = !engine.busy && engine.erasing == null && !c.takes.isEmpty() && !c.recording();
            row("Erase transmitter " + c.id(), detail, can ? Ui.BAD : Ui.DIM, can ? v -> askErase(c) : null);
        }

        header("About");
        row("Version " + engine.version(), "Updates and source code on GitHub", Ui.TEXT,
                v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(HOME))));
        row("Share USB report", "What the phone sees, for bug reports", Ui.TEXT,
                v -> open(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, engine.report()), null)));
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setMessage("No app can open this.")
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    // ---- Rows ----

    private void header(String text) {
        TextView t = Ui.text(this, 13, Ui.DIM);
        t.setText(text);
        t.setPadding(dp(20), dp(24), dp(20), dp(4));
        t.setAccessibilityHeading(true);
        page.addView(t);
    }

    private LinearLayout row(String title, String detail, int color, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(64));
        r.setPadding(dp(20), dp(10), dp(20), dp(10));
        LinearLayout texts = Ui.column(this);
        TextView a = Ui.text(this, 16, color), b = Ui.text(this, 13, Ui.DIM);
        a.setText(title);
        b.setText(detail);
        texts.addView(a);
        texts.addView(b);
        r.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        if (l != null) {
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new ColorDrawable(Ui.WHITE)));
            r.setOnClickListener(l);
        }
        page.addView(r);
        return r;
    }

    private void toggle(String title, String detail, boolean on, Consumer<Boolean> set) {
        Switch s = new Switch(this);
        LinearLayout r = row(title, detail, Ui.TEXT, v -> s.toggle());
        int[][] states = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(states, new int[]{Ui.WHITE, Ui.DIM}));
        s.setTrackTintList(new ColorStateList(states, new int[]{0xFFBDBDBD, Ui.OFF}));
        s.setContentDescription(title);
        s.setChecked(on);
        s.setOnCheckedChangeListener((v, c) -> set.accept(c));
        r.addView(s);
    }

    // ---- Folder ----

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        try {
            startActivityForResult(i, PICK_FOLDER);
        } catch (ActivityNotFoundException e) {
            new AlertDialog.Builder(this).setMessage("This phone has no folder picker.")
                    .setPositiveButton(android.R.string.ok, null).show();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK_FOLDER || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        getContentResolver().takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        settings.setFolder(tree);
        render();
    }

    // ---- Erase ----

    private void askErase(Card c) {
        engine.countUncopied(c, missing -> {
            if (isFinishing() || isDestroyed()) return;
            int n = c.takes.size();
            String what = n == 1 ? "The recording" : "All " + n + " recordings";
            String warn = missing == 0 ? (n == 1 ? "It is" : "They are all") + " on this phone."
                    : missing == n ? (n == 1 ? "It is NOT" : "None of them are") + " on this phone."
                    : missing + " of them " + (missing == 1 ? "is" : "are") + " NOT on this phone.";
            AlertDialog d = new AlertDialog.Builder(this)
                    .setTitle("Erase transmitter " + c.id() + "?")
                    .setMessage(what + " (" + Format.size(c.bytes()) + ") will be deleted from the transmitter. "
                            + "This cannot be undone.\n\n" + warn)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(missing == 0 ? "Erase" : "Erase anyway", (x, y) -> engine.erase(c))
                    .show();
            d.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(Ui.BAD);
        });
    }
}
