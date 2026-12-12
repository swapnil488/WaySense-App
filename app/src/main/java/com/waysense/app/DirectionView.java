package com.waysense.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** Big, glanceable symbol for the current instruction: arrow ahead / left / right, stop, steps down. */
public final class DirectionView extends View {

    enum Kind { AHEAD, LEFT, RIGHT, BEAR_LEFT, BEAR_RIGHT, CAUTION, STOP, DROP, PAUSED }

    private static final int GREEN = Color.rgb(48, 209, 88);
    private static final int AMBER = Color.rgb(255, 179, 64);
    private static final int RED = Color.rgb(255, 69, 58);
    private static final int PURPLE = Color.rgb(191, 90, 242);
    private static final int GREY = Color.rgb(99, 99, 102);

    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private Kind kind = Kind.PAUSED;

    public DirectionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        glyph.setColor(Color.WHITE);
        glyph.setStyle(Paint.Style.FILL);
        glyph.setStrokeCap(Paint.Cap.ROUND);
        glyph.setStrokeJoin(Paint.Join.ROUND);
    }

    void setKind(Kind k) {
        if (k == kind) return;
        kind = k;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float r = Math.min(w, h) / 2f;
        float cx = w / 2f, cy = h / 2f;
        disc.setColor(colorFor(kind));
        c.drawCircle(cx, cy, r, disc);
        float u = r / 10f;                    // drawing unit
        glyph.setStyle(Paint.Style.FILL);
        path.reset();
        switch (kind) {
            case AHEAD:
                arrow(cx, cy, u, 0f);
                break;
            case LEFT:
                arrow(cx, cy, u, -90f);
                break;
            case RIGHT:
                arrow(cx, cy, u, 90f);
                break;
            case BEAR_LEFT:
                arrow(cx, cy, u, -40f);
                break;
            case BEAR_RIGHT:
                arrow(cx, cy, u, 40f);
                break;
            case CAUTION: {
                // "!" : something ahead, not close yet
                c.drawRoundRect(cx - 1.1f * u, cy - 5.5f * u, cx + 1.1f * u, cy + 1.5f * u, u, u, glyph);
                c.drawCircle(cx, cy + 4.2f * u, 1.3f * u, glyph);
                return;
            }
            case STOP: {
                // octagon outline + bar
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(22.5 + 45 * i);
                    float x = cx + (float) Math.cos(a) * 6.2f * u, y = cy + (float) Math.sin(a) * 6.2f * u;
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                path.close();
                glyph.setStyle(Paint.Style.STROKE);
                glyph.setStrokeWidth(1.3f * u);
                c.drawPath(path, glyph);
                glyph.setStyle(Paint.Style.FILL);
                c.drawRoundRect(cx - 3.6f * u, cy - 0.9f * u, cx + 3.6f * u, cy + 0.9f * u, u, u, glyph);
                return;
            }
            case DROP: {
                // stairs going down
                glyph.setStyle(Paint.Style.STROKE);
                glyph.setStrokeWidth(1.2f * u);
                path.moveTo(cx - 5f * u, cy - 4f * u);
                path.lineTo(cx - 2f * u, cy - 4f * u);
                path.lineTo(cx - 2f * u, cy - 1f * u);
                path.lineTo(cx + 1f * u, cy - 1f * u);
                path.lineTo(cx + 1f * u, cy + 2f * u);
                path.lineTo(cx + 4f * u, cy + 2f * u);
                path.lineTo(cx + 4f * u, cy + 5f * u);
                c.drawPath(path, glyph);
                return;
            }
            case PAUSED:
            default:
                c.drawRoundRect(cx - 3f * u, cy - 4f * u, cx - 1f * u, cy + 4f * u, u / 2, u / 2, glyph);
                c.drawRoundRect(cx + 1f * u, cy - 4f * u, cx + 3f * u, cy + 4f * u, u / 2, u / 2, glyph);
                return;
        }
        c.drawPath(path, glyph);
    }

    /** Arrow pointing up, rotated by deg (+ = clockwise / right). */
    private void arrow(float cx, float cy, float u, float deg) {
        float[][] pts = {
                {0f, -6f}, {5f, -0.5f}, {1.8f, -0.5f}, {1.8f, 5.5f},
                {-1.8f, 5.5f}, {-1.8f, -0.5f}, {-5f, -0.5f}
        };
        double a = Math.toRadians(deg);
        float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
        for (int i = 0; i < pts.length; i++) {
            float x = pts[i][0] * u, y = pts[i][1] * u;
            float rx = x * cs - y * sn, ry = x * sn + y * cs;
            if (i == 0) path.moveTo(cx + rx, cy + ry); else path.lineTo(cx + rx, cy + ry);
        }
        path.close();
    }

    private static int colorFor(Kind k) {
        switch (k) {
            case AHEAD: return GREEN;
            case LEFT: case RIGHT: case BEAR_LEFT: case BEAR_RIGHT: case CAUTION: return AMBER;
            case STOP: return RED;
            case DROP: return PURPLE;
            default: return GREY;
        }
    }
}
