package com.waysense.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Draws, over the camera image: depth points blocking the lane (red), drop-off points (magenta),
 * detection boxes with their measured distance, and the walking lane up to 1 m on the floor.
 */
public class OverlayView extends View {

    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint();
    private final Paint lanePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint laneFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guideText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint obstacleDot = new Paint();
    private final Paint dropDot = new Paint();
    private final RectF tmp = new RectF();
    private final Path lanePath = new Path();
    private final float[] p = new float[2];
    private final float[] q = new float[2];
    private final float density;

    private List<Detection> detections = Collections.emptyList();
    private Scene scene;
    private ViewMapping mapping;
    private boolean hazard;

    public OverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        boxPaint.setStyle(Paint.Style.STROKE);
        textPaint.setColor(Color.BLACK);
        textPaint.setTextSize(13f * density);
        textPaint.setFakeBoldText(true);
        lanePaint.setStyle(Paint.Style.STROKE);
        lanePaint.setStrokeWidth(2f * density);
        lanePaint.setPathEffect(new DashPathEffect(new float[]{12f * density, 8f * density}, 0));
        laneFill.setStyle(Paint.Style.FILL);
        guideText.setColor(Color.WHITE);
        guideText.setTextSize(12f * density);
        guideText.setShadowLayer(3f, 0, 0, Color.BLACK);
        obstacleDot.setColor(0xCCFF1744);
        dropDot.setColor(0xCCE040FB);
    }

    public void setResults(List<Detection> detections, Scene scene, ViewMapping mapping, boolean hazard) {
        this.detections = detections;
        this.scene = scene;
        this.mapping = mapping;
        this.hazard = hazard;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mapping == null) return;
        // The overlay covers the same area as the GL view, but scale in case sizes differ.
        float kx = mapping.viewWidth > 0 ? getWidth() / (float) mapping.viewWidth : 1f;
        float ky = mapping.viewHeight > 0 ? getHeight() / (float) mapping.viewHeight : 1f;
        canvas.save();
        canvas.scale(kx, ky);

        drawLane(canvas);

        if (scene != null) {
            float r = 3f * density;
            for (int i = 0; i < scene.obstacleCount; i++) {
                mapping.uprightToView(scene.obstaclePts[2 * i], scene.obstaclePts[2 * i + 1], p);
                canvas.drawCircle(p[0], p[1], r, obstacleDot);
            }
            for (int i = 0; i < scene.dropCount; i++) {
                mapping.uprightToView(scene.dropPts[2 * i], scene.dropPts[2 * i + 1], p);
                canvas.drawCircle(p[0], p[1], r, dropDot);
            }
        }

        for (Detection d : detections) {
            mapping.uprightToView(d.box.left, d.box.top, p);
            mapping.uprightToView(d.box.right, d.box.bottom, q);
            tmp.set(Math.min(p[0], q[0]), Math.min(p[1], q[1]), Math.max(p[0], q[0]), Math.max(p[1], q[1]));
            int color = d.inPath ? 0xFFFF1744 : d.distanceM <= NavigationAdvisor.RANGE_M ? 0xFFFFC107 : 0x99FFFFFF;
            boxPaint.setColor(color);
            boxPaint.setStrokeWidth((d.inPath ? 4f : 2f) * density);
            labelBg.setColor(color);
            canvas.drawRect(tmp, boxPaint);

            String dist = Float.isInfinite(d.distanceM) || d.distanceM > 9.9f ? ""
                    : String.format(Locale.US, " %.1fm", d.distanceM);
            String label = d.label + dist;
            float tw = textPaint.measureText(label);
            float th = textPaint.getTextSize();
            float top = Math.max(0f, tmp.top - th - 6f);
            canvas.drawRect(tmp.left, top, tmp.left + tw + 12f, top + th + 6f, labelBg);
            canvas.drawText(label, tmp.left + 6f, top + th, textPaint);
        }
        canvas.restore();
    }

    /** Walking lane (±0.35 m) from 0.3 m to 1 m ahead, drawn on the floor. */
    private void drawLane(Canvas canvas) {
        float half = NavigationAdvisor.HALF_LANE_M;
        float far = NavigationAdvisor.RANGE_M;
        float near = 0.3f;
        float[] nl = new float[2], nr = new float[2], fl = new float[2], fr = new float[2];
        if (!mapping.floorToView(near, -half, nl) || !mapping.floorToView(near, half, nr)
                || !mapping.floorToView(far, -half, fl) || !mapping.floorToView(far, half, fr)) {
            return;
        }
        lanePath.reset();
        lanePath.moveTo(nl[0], nl[1]);
        lanePath.lineTo(fl[0], fl[1]);
        lanePath.lineTo(fr[0], fr[1]);
        lanePath.lineTo(nr[0], nr[1]);
        lanePath.close();

        int color = hazard ? 0xFFFF5252 : 0xFF69F0AE;
        laneFill.setColor((color & 0x00FFFFFF) | 0x30000000);
        lanePaint.setColor(color);
        canvas.drawPath(lanePath, laneFill);
        canvas.drawPath(lanePath, lanePaint);

        float[] l1 = new float[2], r1 = new float[2];
        if (mapping.floorToView(far, -1f, l1) && mapping.floorToView(far, 1f, r1)) {
            canvas.drawLine(l1[0], l1[1], r1[0], r1[1], lanePaint);
            canvas.drawText(String.format(Locale.US, "%.1f m", far), r1[0] - 48f * density, r1[1] - 6f * density, guideText);
        }
    }
}
