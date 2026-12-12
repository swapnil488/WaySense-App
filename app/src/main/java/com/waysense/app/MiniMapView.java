package com.waysense.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Top-down "radar" of the remembered floor around the user (heading always up): red = obstacle,
 * dark green = floor seen clear, transparent = not seen yet. The white triangle is the user, the
 * green line the route the planner chose and how far it is clear.
 */
public final class MiniMapView extends View {

    static final int SIZE = 48;                       // cells shown across (4.8 m)

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cell = new Paint();
    private final Paint user = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint route = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private float[] cells;
    private boolean hasRoute;
    private float routeDeg, routeClearM;

    public MiniMapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = getResources().getDisplayMetrics().density;
        bg.setColor(Color.argb(170, 0, 0, 0));
        user.setColor(Color.WHITE);
        route.setColor(Color.rgb(48, 209, 88));
        route.setStrokeWidth(3f * d);
        route.setStrokeCap(Paint.Cap.ROUND);
        label.setColor(Color.argb(200, 255, 255, 255));
        label.setTextSize(10f * d);
    }

    void update(float[] snapshot, boolean hasRoute, float routeDeg, float routeClearM) {
        this.cells = snapshot;
        this.hasRoute = hasRoute;
        this.routeDeg = routeDeg;
        this.routeClearM = routeClearM;
        invalidate();
    }

    void clear() {
        cells = null;
        hasRoute = false;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float rad = 14f * getResources().getDisplayMetrics().density;
        rect.set(0, 0, w, h);
        c.drawRoundRect(rect, rad, rad, bg);
        float cs = Math.min(w, h) / SIZE;
        float ox = (w - cs * SIZE) / 2f, oy = (h - cs * SIZE) / 2f;
        c.save();
        c.clipRect(ox, oy, ox + cs * SIZE, oy + cs * SIZE);
        if (cells != null && cells.length == SIZE * SIZE) {
            for (int r = 0; r < SIZE; r++) {
                for (int col = 0; col < SIZE; col++) {
                    float v = cells[r * SIZE + col];
                    if (v > OccupancyMap.BLOCKED) cell.setColor(Color.rgb(255, 69, 58));
                    else if (v > 0.2f) cell.setColor(Color.argb(140, 255, 69, 58));
                    else if (v < OccupancyMap.FREE) cell.setColor(Color.argb(150, 30, 120, 60));
                    else continue;
                    c.drawRect(ox + col * cs, oy + r * cs, ox + (col + 1) * cs, oy + (r + 1) * cs, cell);
                }
            }
        }
        // user position: centre column, a quarter up from the bottom (matches OccupancyMap.snapshot)
        float ux = ox + (SIZE / 2f + 0.5f) * cs;
        float uy = oy + (SIZE - 1 - SIZE / 4f + 0.5f) * cs;
        if (hasRoute) {
            double a = Math.toRadians(routeDeg);
            float len = Math.min(routeClearM, PathPlanner.LOOK_M) / OccupancyMap.CELL_M * cs;
            c.drawLine(ux, uy, ux + (float) Math.sin(a) * len, uy - (float) Math.cos(a) * len, route);
        }
        float t = 1.6f * cs;
        path.reset();
        path.moveTo(ux, uy - 2.2f * t);
        path.lineTo(ux + 1.3f * t, uy + 1.2f * t);
        path.lineTo(ux - 1.3f * t, uy + 1.2f * t);
        path.close();
        c.drawPath(path, user);
        c.restore();
        c.drawText("memory", ox + 6f, oy + label.getTextSize() + 4f, label);
    }
}
