package com.kouzex.thorsms4;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

final class TopographicBackground extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path upperContours = new Path();
    private final Path lowerContours = new Path();
    private final float density;
    private int alpha = 255;
    private Shader lighting;

    TopographicBackground(float density) {
        this.density = density;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float width = bounds.width();
        float height = bounds.height();
        if (width <= 0 || height <= 0) return;
        float scale = Math.max(width * 0.64f, height * 0.48f);
        lighting = new RadialGradient(width * 0.86f, height * 0.12f, scale,
            0xff191919, 0xff0b0b0b, Shader.TileMode.CLAMP);
        contourLines(upperContours, width * 0.93f, height * 0.12f, scale, -0.53);
        contourLines(lowerContours, -width * 0.10f, height * 0.90f, scale * 0.64f, 0.44);
    }

    private static void contourLines(Path path, float centerX, float centerY, float scale, double rotation) {
        path.reset();
        double cos = Math.cos(rotation);
        double sin = Math.sin(rotation);
        for (int ring = 0; ring < 18; ring++) {
            float radius = (0.075f + ring * 0.058f) * scale;
            for (int step = 0; step < 128; step++) {
                double angle = step * Math.PI / 64;
                double shape = 1 + 0.17 * Math.sin(3 * angle + 0.7)
                    + 0.07 * Math.cos(5 * angle - 0.4);
                double x = radius * shape * Math.cos(angle);
                double y = radius * shape * Math.sin(angle) * 0.67;
                float px = centerX + (float) (x * cos - y * sin) - ring * scale * 0.010f;
                float py = centerY + (float) (x * sin + y * cos) + ring * scale * 0.004f;
                if (step == 0) path.moveTo(px, py);
                else path.lineTo(px, py);
            }
            path.close();
        }
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int saved = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff0b0b0b);
        paint.setShader(lighting);
        paint.setAlpha(alpha);
        canvas.drawRect(0, 0, bounds.width(), bounds.height(), paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density * 0.55f);
        paint.setColor(0xffb0b0b0);
        paint.setAlpha(alpha * 28 / 255);
        canvas.drawPath(upperContours, paint);
        paint.setAlpha(alpha * 16 / 255);
        canvas.drawPath(lowerContours, paint);
        canvas.restoreToCount(saved);
    }

    @Override public void setAlpha(int value) {
        alpha = value;
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() {
        return alpha == 255 ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT;
    }
}
