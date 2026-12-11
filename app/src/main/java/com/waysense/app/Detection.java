package com.waysense.app;

import android.graphics.RectF;

/** One detected object. Box coordinates are normalised (0..1) to the upright camera frame. */
final class Detection {
    final int cls;
    final String label;
    final float score;
    final RectF box;

    // Filled in by DepthObstacleFinder (from depth) or BoxGroundEstimator (fallback)
    float distanceM = Float.POSITIVE_INFINITY;
    float lateralLeftM = 0f;
    float lateralRightM = 0f;
    boolean inPath = false;

    Detection(int cls, String label, float score, RectF box) {
        this.cls = cls;
        this.label = label;
        this.score = score;
        this.box = box;
    }

    /** Doors and windows are not things you walk into; everything else the model knows is. */
    boolean isBlocking() {
        return !"door".equals(label) && !"window".equals(label);
    }

    /** The phone looks down, so the wearer's own feet / legs show up low in the frame as "person". */
    boolean isOwnBody() {
        return "person".equals(label) && box.top > 0.5f;
    }
}
