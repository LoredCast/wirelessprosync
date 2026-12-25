package io.github.loredcast.wirelessprosync;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.widget.SeekBar;

/** A seek bar drawn as the waveform of the recording. */
final class WaveBar extends SeekBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] peaks;

    WaveBar(Context c) {
        super(c);
        setPadding(0, 0, 0, 0);
        setThumb(new ColorDrawable(0));
        setProgressDrawable(new ColorDrawable(0));
        setBackground(null);
    }

    void setPeaks(float[] p) {
        peaks = p;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (peaks == null) return;
        // Quiet recordings are normal with 32-bit float; scale to the loudest part.
        float max = 0.001f;
        for (float p : peaks) max = Math.max(max, p);
        float step = (float) getWidth() / peaks.length, h = getHeight(), min = step / 2;
        float played = getMax() == 0 ? 0 : getWidth() * (float) getProgress() / getMax();
        paint.setStrokeWidth(step * 0.6f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < peaks.length; i++) {
            float x = (i + 0.5f) * step;
            float half = Math.max(min, (float) Math.sqrt(peaks[i] / max) * (h - step) / 2);
            paint.setColor(x <= played ? Ui.WHITE : 0xFF4A4A4A);
            c.drawLine(x, h / 2 - half, x, h / 2 + half, paint);
        }
    }
}
