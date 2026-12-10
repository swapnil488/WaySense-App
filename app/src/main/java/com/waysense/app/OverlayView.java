package com.waysense.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import java.util.Collections;
import java.util.List;

/** Draws detected objects and the Left / Centre / Right blockage bars over the camera preview. */
public final class OverlayView extends View {

    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textBg = new Paint();
    private final Paint bar = new Paint();
    private final Paint divider = new Paint();
    private final RectF tmp = new RectF();

    private List<Detection> detections = Collections.emptyList();
    private NavigationEngine.Decision decision;
    private int frameW = 3, frameH = 4;

    public OverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = getResources().getDisplayMetrics().density;
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(3 * d);
        box.setColor(Color.rgb(255, 214, 10));
        text.setColor(Color.BLACK);
        text.setTextSize(14 * d);
        text.setFakeBoldText(true);
        textBg.setColor(Color.rgb(255, 214, 10));
        divider.setColor(Color.argb(120, 255, 255, 255));
        divider.setStrokeWidth(1.5f * d);
    }

    void update(List<Detection> dets, int frameW, int frameH, NavigationEngine.Decision decision) {
        this.detections = dets;
        this.frameW = Math.max(1, frameW);
        this.frameH = Math.max(1, frameH);
        this.decision = decision;
        invalidate();
    }

    void clear() {
        detections = Collections.emptyList();
        decision = null;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        // Same fit-centre placement the PreviewView uses.
        float vw = getWidth(), vh = getHeight();
        float scale = Math.min(vw / frameW, vh / frameH);
        float dw = frameW * scale, dh = frameH * scale;
        float ox = (vw - dw) / 2f, oy = (vh - dh) / 2f;

        c.drawLine(ox + dw / 3f, oy, ox + dw / 3f, oy + dh, divider);
        c.drawLine(ox + 2 * dw / 3f, oy, ox + 2 * dw / 3f, oy + dh, divider);

        for (Detection d : detections) {
            tmp.set(ox + d.box.left * dw, oy + d.box.top * dh, ox + d.box.right * dw, oy + d.box.bottom * dh);
            c.drawRect(tmp, box);
            String label = d.label + " " + Math.round(d.score * 100) + "%";
            float tw = text.measureText(label);
            float th = text.getTextSize();
            c.drawRect(tmp.left, tmp.top - th - 6, tmp.left + tw + 12, tmp.top, textBg);
            c.drawText(label, tmp.left + 6, tmp.top - 6, text);
        }

        if (decision != null) {
            float[] v = {decision.left, decision.centre, decision.right};
            float barH = 14 * getResources().getDisplayMetrics().density;
            for (int s = 0; s < 3; s++) {
                float x0 = ox + s * dw / 3f + 8, x1 = ox + (s + 1) * dw / 3f - 8;
                bar.setColor(Color.argb(140, 0, 0, 0));
                c.drawRect(x0, oy + dh - barH - 8, x1, oy + dh - 8, bar);
                float f = Math.max(0f, Math.min(1f, v[s]));
                bar.setColor(f > 0.45f ? Color.rgb(255, 69, 58) : f > 0.25f ? Color.rgb(255, 159, 10) : Color.rgb(48, 209, 88));
                c.drawRect(x0, oy + dh - barH - 8, x0 + (x1 - x0) * Math.max(0.03f, f), oy + dh - 8, bar);
            }
        }
    }
}
