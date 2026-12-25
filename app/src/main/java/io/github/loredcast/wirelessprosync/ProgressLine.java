package io.github.loredcast.wirelessprosync;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Thin progress line. */
final class ProgressLine extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float value;

    ProgressLine(Context c) {
        super(c);
    }

    void set(float v) {
        value = v;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float h = getHeight(), w = getWidth();
        p.setColor(Ui.LINE);
        c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
        p.setColor(Ui.WHITE);
        if (value > 0) c.drawRoundRect(0, 0, Math.max(h, w * value), h, h / 2, h / 2, p);
    }
}
