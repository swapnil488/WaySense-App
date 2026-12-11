package com.waysense.app;

import java.util.List;

/**
 * Fallback when the depth map isn't available (phone without ARCore Depth, or depth still
 * warming up): guess distance from where each box meets the floor, using the camera tilt.
 * Much less reliable than depth — only objects the detector recognises can be found.
 */
class BoxGroundEstimator {

    private static final float CUT_OFF = 0.97f; // box touches the bottom edge of the frame

    public Scene process(List<Detection> detections, Geometry g) {
        Scene s = new Scene();
        s.fromDepth = false;
        float half = NavigationAdvisor.HALF_LANE_M;
        float side = NavigationAdvisor.SIDE_LANE_M;
        Detection nearest = null;
        for (Detection d : detections) {
            measure(d, g);
            if (!d.isBlocking() || d.distanceM > NavigationAdvisor.RANGE_M) continue;
            if (overlaps(d, -half, half)) {
                d.inPath = true;
                if (nearest == null || d.distanceM < nearest.distanceM) nearest = d;
            }
            if (overlaps(d, -half - side, -half)) s.leftFree = false;
            if (overlaps(d, half, half + side)) s.rightFree = false;
        }
        if (nearest != null) {
            s.centreBlocked = true;
            s.nearestM = nearest.distanceM;
            s.nearestLateralM = (nearest.lateralLeftM + nearest.lateralRightM) / 2f;
            s.cause = nearest.label;
        }
        return s;
    }

    private static void measure(Detection d, Geometry g) {
        boolean cut = d.box.bottom >= CUT_OFF;
        float row = cut ? 1f : d.box.bottom;
        float[] left = g.groundFromImage(d.box.left, row);
        float[] right = g.groundFromImage(d.box.right, row);
        d.inPath = false;
        if (left == null || right == null) {
            d.distanceM = Float.POSITIVE_INFINITY;
            return;
        }
        d.distanceM = left[0];
        d.lateralLeftM = left[1];
        d.lateralRightM = right[1];
    }

    private static boolean overlaps(Detection d, float from, float to) {
        return Math.min(d.lateralRightM, to) > Math.max(d.lateralLeftM, from);
    }
}
