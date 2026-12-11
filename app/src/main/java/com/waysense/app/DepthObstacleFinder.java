package com.waysense.app;

import java.util.Arrays;
import java.util.List;

/**
 * Finds obstacles from the ARCore depth map, whatever they are.
 *
 * Every depth pixel is turned into a 3D point in ARCore's gravity-aligned world (+Y up), then
 * expressed relative to the user: metres ahead, metres to the side, height above the floor.
 * Anything sticking up from the floor inside the walking lane and within range blocks the path,
 * whether or not the detector has a name for it. Floor that suddenly drops away is a drop-off.
 */
class DepthObstacleFinder {

    /** Assumed camera height when ARCore hasn't found the floor plane yet. */
    public static final float DEFAULT_CAMERA_HEIGHT_M = 1.3f;   // phone on a chest mount

    private static final float MIN_FORWARD_M = 0.15f;
    private static final float MAX_FORWARD_M = 3.0f;
    private static final float OBSTACLE_MIN_HEIGHT_M = 0.12f; // ignore floor texture / noise
    private static final float OBSTACLE_MAX_HEIGHT_M = 2.0f;  // above head height doesn't matter
    private static final float DROP_DEPTH_M = 0.25f;          // floor this far below = drop-off
    private static final float DROP_RANGE_M = 1.5f;
    private static final float FLOOR_BAND_M = 0.10f;

    private static final int MIN_BLOCK_POINTS = 30;  // depth pixels needed to call a lane blocked
    private static final int MIN_DROP_POINTS = 60;

    // Per-pixel results of the last frame (reused)
    private float[] ptX = new float[0], ptY = new float[0], ptFwd = new float[0];
    private byte[] ptKind = new byte[0];
    private int ptCount;
    private float[] centreFwd = new float[0];
    private float[] centreH = new float[0];
    private static final float STEP_MAX_HEIGHT_M = 0.35f; // lane blocked only this high = a step

    private static final byte KIND_OBSTACLE = 1;
    private static final byte KIND_CENTRE = 2;   // obstacle inside the walking lane, within range
    private static final byte KIND_DROP = 3;

    public Scene process(FrameData d) {
        Scene s = new Scene();
        s.fromDepth = true;
        int dw = d.depthWidth, dh = d.depthHeight;
        int n = dw * dh;
        if (ptX.length < n) {
            ptX = new float[n];
            ptY = new float[n];
            ptFwd = new float[n];
            ptKind = new byte[n];
            centreFwd = new float[n];
            centreH = new float[n];
        }
        ptCount = 0;

        float[] m = d.pose;
        float camX = m[12], camY = m[13], camZ = m[14];
        // Camera looks along its -Z axis; keep only the horizontal part as "ahead"
        float fx3 = -m[8], fz3 = -m[10];
        float hn = (float) Math.sqrt(fx3 * fx3 + fz3 * fz3);
        if (hn < 0.2f) return s; // pointing straight at the floor or ceiling: no sense of "ahead"
        float fwdX = fx3 / hn, fwdZ = fz3 / hn;
        float rightX = -fwdZ, rightZ = fwdX;   // forward x up
        float floorY = Float.isNaN(d.floorY) ? camY - DEFAULT_CAMERA_HEIGHT_M : d.floorY;

        float half = NavigationAdvisor.HALF_LANE_M;
        float side = NavigationAdvisor.SIDE_LANE_M;
        float range = NavigationAdvisor.RANGE_M;
        float[] t2i = d.texToImage;
        float ox = t2i[0], oy = t2i[1];
        float axX = t2i[2] - ox, axY = t2i[3] - oy, ayX = t2i[4] - ox, ayY = t2i[5] - oy;

        int centre = 0, left = 0, right = 0, drop = 0, laneFloor = 0;
        float latSum = 0f, latMin = Float.POSITIVE_INFINITY, latMax = Float.NEGATIVE_INFINITY;
        float dropNearest = Float.POSITIVE_INFINITY;

        for (int v = 0; v < dh; v++) {
            float tv = (v + 0.5f) / dh;                       // texture-normalised
            float ny = (tv * d.texH - d.texCy) / d.texFy;
            for (int u = 0; u < dw; u++) {
                int mm = d.depth[v * dw + u] & 0xFFFF;
                if (mm == 0) continue;
                float z = mm / 1000f;
                float tu = (u + 0.5f) / dw;
                // Camera coordinates (OpenGL style: +X right, +Y up, -Z forward)
                float xc = (tu * d.texW - d.texCx) / d.texFx * z;
                float yc = -ny * z;
                float zc = -z;
                float wx = m[0] * xc + m[4] * yc + m[8] * zc + camX;
                float wy = m[1] * xc + m[5] * yc + m[9] * zc + camY;
                float wz = m[2] * xc + m[6] * yc + m[10] * zc + camZ;
                float rx = wx - camX, rz = wz - camZ;
                float fwd = rx * fwdX + rz * fwdZ;
                if (fwd < MIN_FORWARD_M || fwd > MAX_FORWARD_M) continue;
                float lat = rx * rightX + rz * rightZ;
                float h = wy - floorY;

                byte kind = 0;
                if (h > OBSTACLE_MIN_HEIGHT_M && h < OBSTACLE_MAX_HEIGHT_M) {
                    kind = KIND_OBSTACLE;
                    if (fwd <= range) {
                        if (lat >= -half && lat <= half) {
                            kind = KIND_CENTRE;
                            centreH[centre] = h;
                            centreFwd[centre++] = fwd;
                            latSum += lat;
                            if (lat < latMin) latMin = lat;
                            if (lat > latMax) latMax = lat;
                        } else if (lat < -half && lat >= -half - side) {
                            left++;
                        } else if (lat > half && lat <= half + side) {
                            right++;
                        }
                    }
                } else if (h < -DROP_DEPTH_M && Math.abs(lat) <= half && fwd <= DROP_RANGE_M) {
                    kind = KIND_DROP;
                    drop++;
                    if (fwd < dropNearest) dropNearest = fwd;
                } else if (Math.abs(h) <= FLOOR_BAND_M && Math.abs(lat) <= half && fwd <= DROP_RANGE_M) {
                    laneFloor++;
                }

                if (kind != 0) {
                    float xs = ox + tu * axX + tv * ayX;      // image-normalised
                    float ys = oy + tu * axY + tv * ayY;
                    float xu, yu;
                    switch (d.rotation) {
                        case 90: xu = 1f - ys; yu = xs; break;
                        case 180: xu = 1f - xs; yu = 1f - ys; break;
                        case 270: xu = ys; yu = 1f - xs; break;
                        default: xu = xs; yu = ys; break;
                    }
                    ptX[ptCount] = xu;
                    ptY[ptCount] = yu;
                    ptFwd[ptCount] = fwd;
                    ptKind[ptCount] = kind;
                    ptCount++;
                }
            }
        }

        if (centre >= MIN_BLOCK_POINTS) {
            s.centreBlocked = true;
            // 10th percentile = nearest part of the obstacle, robust to a few noisy pixels
            Arrays.sort(centreFwd, 0, centre);
            s.nearestM = centreFwd[centre / 10];
            s.nearestLateralM = latSum / centre;
            boolean spansLane = latMax - latMin > 1.6f * half;
            Arrays.sort(centreH, 0, centre);
            float tallest = centreH[Math.min(centre - 1, (int) (centre * 0.9f))];
            s.stepUp = spansLane && tallest < STEP_MAX_HEIGHT_M;
            s.wallLike = !s.stepUp && spansLane && left >= MIN_BLOCK_POINTS && right >= MIN_BLOCK_POINTS;
        }
        s.leftFree = left < MIN_BLOCK_POINTS;
        s.rightFree = right < MIN_BLOCK_POINTS;
        // Glossy floors reflect and look like holes; demand that a real share of the lane drops away.
        if (drop >= MIN_DROP_POINTS && drop >= 0.4f * (drop + laneFloor)) {
            s.dropOff = true;
            s.dropM = dropNearest;
        }

        // Points for the overlay
        s.obstaclePts = new float[2 * centre];
        s.dropPts = new float[2 * drop];
        for (int i = 0; i < ptCount; i++) {
            if (ptKind[i] == KIND_CENTRE && s.obstacleCount < centre) {
                s.obstaclePts[2 * s.obstacleCount] = ptX[i];
                s.obstaclePts[2 * s.obstacleCount + 1] = ptY[i];
                s.obstacleCount++;
            } else if (ptKind[i] == KIND_DROP && s.dropCount < drop) {
                s.dropPts[2 * s.dropCount] = ptX[i];
                s.dropPts[2 * s.dropCount + 1] = ptY[i];
                s.dropCount++;
            }
        }
        return s;
    }

    /**
     * Gives each detection a distance (median of the obstacle depth points inside its box) and
     * names the thing blocking the lane after the detection that covers most of it.
     */
    public void label(Scene s, List<Detection> detections) {
        float[] tmp = new float[Math.max(1, ptCount)];
        Detection best = null;
        int bestCentre = 0;
        for (Detection det : detections) {
            int k = 0, inCentre = 0;
            for (int i = 0; i < ptCount; i++) {
                byte kind = ptKind[i];
                if (kind != KIND_OBSTACLE && kind != KIND_CENTRE) continue;
                if (!det.box.contains(ptX[i], ptY[i])) continue;
                tmp[k++] = ptFwd[i];
                if (kind == KIND_CENTRE) inCentre++;
            }
            if (k >= 5) {
                Arrays.sort(tmp, 0, k);
                det.distanceM = tmp[k / 2];
            }
            det.inPath = inCentre >= 5;
            if (inCentre > bestCentre) {
                bestCentre = inCentre;
                best = det;
            }
        }
        if (s.centreBlocked && best != null && bestCentre >= 0.25f * s.obstacleCount) {
            s.cause = best.label;
        }
    }

    /** Sensor-normalised image point -> upright-normalised point for a clockwise rotation. */
    static float[] toUpright(float xs, float ys, int rotation) {
        switch (rotation) {
            case 90:
                return new float[]{1f - ys, xs};
            case 180:
                return new float[]{1f - xs, 1f - ys};
            case 270:
                return new float[]{ys, 1f - xs};
            default:
                return new float[]{xs, ys};
        }
    }

    /** Inverse of {@link #toUpright}. */
    static float[] toSensor(float xu, float yu, int rotation) {
        switch (rotation) {
            case 90:
                return new float[]{yu, 1f - xu};
            case 180:
                return new float[]{1f - xu, 1f - yu};
            case 270:
                return new float[]{1f - yu, xu};
            default:
                return new float[]{xu, yu};
        }
    }
}
