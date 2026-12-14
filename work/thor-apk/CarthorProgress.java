package com.kouzex.thorsms4;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.widget.ProgressBar;

/** A determinate transfer meter with the same clipped corners as the action buttons. */
final class CarthorProgress extends ProgressBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path track = new Path();
    private final Path fill = new Path();

    CarthorProgress(Context context) {
        super(context, null, android.R.attr.progressBarStyleHorizontal);
        setIndeterminate(false);
        setMax(1000);
        setContentDescription("Transfer progress");
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        float width = getWidth();
        float height = getHeight();
        float corner = height * 0.55f;
        track.reset();
        track.moveTo(0, 0);
        track.lineTo(width - corner, 0);
        track.lineTo(width, corner);
        track.lineTo(width, height);
        track.lineTo(corner, height);
        track.lineTo(0, height - corner);
        track.close();
        paint.setColor(0xff343434);
        canvas.drawPath(track, paint);
        float fraction = getProgress() / (float) getMax();
        if (fraction > 0) {
            float edge = width * fraction;
            float bevel = Math.min(corner, edge * 0.5f);
            fill.reset();
            fill.moveTo(0, 0);
            fill.lineTo(edge, 0);
            fill.lineTo(fraction == 1 ? edge : edge - bevel, height);
            fill.lineTo(0, height);
            fill.close();
            int save = canvas.save();
            canvas.clipPath(track);
            paint.setColor(0xffeeeeee);
            canvas.drawPath(fill, paint);
            canvas.restoreToCount(save);
        }
        paint.setColor(0x66121212);
        paint.setStrokeWidth(Math.max(1, height / 10));
        for (int index = 1; index < 8; index++) {
            float mark = width * index / 8;
            canvas.drawLine(mark + corner * 0.5f, 0, mark - corner * 0.5f, height, paint);
        }
    }
}
