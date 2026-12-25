package io.github.loredcast.wirelessprosync;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Round selection mark. */
final class CheckMark extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tick = new Path();
    private boolean on, enabled;

    CheckMark(Context c) {
        super(c);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    void set(boolean on, boolean enabled) {
        this.on = on;
        this.enabled = enabled;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float s = Math.min(getWidth(), getHeight()), w = s / 12;
        p.setStrokeWidth(w);
        p.setStyle(on ? Paint.Style.FILL : Paint.Style.STROKE);
        p.setColor(on ? Ui.WHITE : enabled ? Ui.OFF : Ui.LINE);
        c.drawCircle(s / 2, s / 2, s / 2 - w, p);
        if (!on) return;
        tick.reset();
        tick.moveTo(s * .29f, s * .52f);
        tick.lineTo(s * .44f, s * .66f);
        tick.lineTo(s * .71f, s * .36f);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Ui.BLACK);
        p.setStrokeWidth(w * 1.3f);
        c.drawPath(tick, p);
    }
}
