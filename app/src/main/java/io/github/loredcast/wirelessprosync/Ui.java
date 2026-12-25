package io.github.loredcast.wirelessprosync;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours and the few building blocks both screens share. */
final class Ui {
    static final int BLACK = Color.BLACK, WHITE = Color.WHITE, TEXT = 0xFFEDEDED, DIM = 0xFF8C8C8C,
            OFF = 0xFF5A5A5A, LINE = 0xFF2A2A2A, BAD = 0xFFFF6B5E;

    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, float sp, int color) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Full-screen black column that keeps clear of the system bars. */
    static LinearLayout screen(Activity a) {
        LinearLayout root = column(a);
        root.setBackgroundColor(BLACK);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            }
            return in;
        });
        return root;
    }

    static LinearLayout titleBar(Context c, String title) {
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(c, 64));
        TextView t = text(c, 22, TEXT);
        t.setText(title);
        t.setTypeface(medium());
        t.setAccessibilityHeading(true);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        return bar;
    }

    static ImageButton icon(Context c, int drawable, String label, View.OnClickListener l) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(drawable);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setContentDescription(label);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        b.setOnClickListener(l);
        b.setMinimumWidth(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        // Inside a list, a focusable child would swallow taps on the row.
        b.setFocusable(false);
        return b;
    }

    static RippleDrawable pill(Context c, int fill, int stroke) {
        GradientDrawable bg = new GradientDrawable(), mask = new GradientDrawable();
        bg.setCornerRadius(dp(c, 26));
        mask.setCornerRadius(dp(c, 26));
        mask.setColor(WHITE);
        if (fill != 0) bg.setColor(fill);
        if (stroke != 0) bg.setStroke(dp(c, 1), stroke);
        return new RippleDrawable(ColorStateList.valueOf(fill == WHITE ? 0x33000000 : 0x33FFFFFF), bg, mask);
    }
}
