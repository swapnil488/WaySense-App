package com.waysense.app;

import android.graphics.RectF;

/** One detected object. {@code box} is normalised to the upright camera frame (0..1). */
final class Detection {
    final int cls;
    final String label;
    final float score;
    final RectF box;

    Detection(int cls, String label, float score, RectF box) {
        this.cls = cls;
        this.label = label;
        this.score = score;
        this.box = box;
    }
}
