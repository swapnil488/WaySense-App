package com.waysense.app;

import java.util.Arrays;
import java.util.List;

/**
 * Checks the walking lane on the floor from the ARCore depth map, whatever is in it.
 *
 * Every trusted depth pixel becomes a 3D point in ARCore's gravity-aligned world (+Y up), then
 * metres ahead / metres sideways / height above the floor. Anything rising from the floor inside
 * the lane blocks it; the floor ending (with floor seen before the edge) is a drop-off.
 *
 * Built for shiny tiled corridors (test videos, Dec 2026), where reflections confuse depth:
 * <ul>
 *   <li>Only raw depth pixels ARCore is confident about are used (reflections score low).</li>
 *   <li>The floor height is measured from the depth points themselves (the height most points
 *       share), not taken from ARCore's floor plane, which can lock onto the mirror image.</li>
 *   <li>A drop-off needs a real edge: floor near the user, then several distance bands in a row
 *       where the floor has gone. Scattered "holes" from reflections don't qualify.</li>
 *   <li>A blocked lane needs a real share of the lane's points to stick up, not a few strays.</li>
 * </ul>
 */
final class DepthObstacleFinder {

    /** Assumed camera height when nothing better is known. */
    static final float DEFAULT_CAMERA_HEIGHT_M = 1.3f;

    private static final int MIN_CONFIDENCE = 110;            // 0..255, raw depth confidence
    private static final float MIN_FORWARD_M = 0.25f;
    private static final float MAX_FORWARD_M = 3.0f;
    private static final float OBSTACLE_MIN_HEIGHT_M = 0.15f; // below this = floor texture / noise
    private static final float OBSTACLE_MAX_HEIGHT_M = 2.0f;  // above head height doesn't matter
    private static final float FLOOR_BAND_M = 0.08f;
    // This far under the floor = floor gone. Was 0.20 m, which missed a single 17 cm step down
    // entirely and found stairs only 0.5 m before the edge (virtual-room test 08).
    private static final float BELOW_M = 0.12f;
    private static final float STEP_MAX_HEIGHT_M = 0.35f;

    private static final int MIN_BLOCK_POINTS = 25;
    private static final float MIN_BLOCK_SHARE = 0.06f;       // of the lane's points within range

    // Drop-off: distance bands of 10 cm from 0.3 m to the end of the lane
    private static final float BAND_START_M = 0.3f;
    private static final float BAND_M = 0.1f;
    private static final int BANDS = 12;                      // 0.3 .. 1.5 m
    private static final int MIN_BAND_POINTS = 6;
    private static final int DROP_BANDS_IN_ROW = 2;

    // Floor height histogram (height relative to the camera), 2 cm bins from -2.0 to -0.5 m
    private static final float HIST_LO = -2.0f, HIST_BIN = 0.02f;
    private static final int HIST_N = 75;
    private final int[] hist = new int[HIST_N];
    private float floorRelSmoothed = Float.NaN;               // floor height relative to camera
    private float floorLocked = Float.NaN;                    // locked floor height (chest mount)
    private float lockCandidate = Float.NaN;
    private int lockFrames = 0;
    private long lowerSince = 0;
    private static final float MIN_CAMERA_HEIGHT_M = 0.90f;   // chest-mounted phone is at least this high
    private static final float MAX_CAMERA_HEIGHT_M = 1.70f;
    private static final float FLOOR_TRACK_M = 0.10f;         // locked floor may drift this much
    private static final int LOCK_FRAMES = 5;
    private static final long RELOCK_MS = 2000;
    private OccupancyMap map;                                 // optional: remembers what was seen
    private static final float MAP_RANGE_M = 4.0f;

    void setMap(OccupancyMap map) { this.map = map; }

    /** Floor height below the camera from earlier walks (negative), or NaN. Helps the first lock. */
    private float floorPrior = Float.NaN;
    private static final float PRIOR_TOLERANCE_M = 0.15f;

    void setFloorPrior(float rel) { floorPrior = rel; }

    /** The locked floor height relative to the camera, or NaN if not locked yet. */
    float lockedFloor() { return floorLocked; }

    void resetFloor() {
        floorLocked = Float.NaN; lockCandidate = Float.NaN; lockFrames = 0; lowerSince = 0;
        floorRelSmoothed = Float.NaN;
    }

    // Per-pixel results of the last frame (reused)
    private float[] ptU = new float[0], ptV = new float[0], ptFwd = new float[0], ptLat = new float[0], ptRel = new float[0];
    private float[] ptX = new float[0], ptY = new float[0];
    private byte[] ptKind = new byte[0];
    private int ptCount;
    private float[] centreFwd = new float[0], centreH = new float[0], centreLat = new float[0];
    private float[] tmpSort = new float[0];
    private float[] wallFwd = new float[0], wallLat = new float[0];   // line fit: lane + one side
    private float[] sideFwdL = new float[0], sideLatL = new float[0], sideFwdR = new float[0], sideLatR = new float[0];
    private static final float WALL_SIDE_BAND_M = 0.35f;  // side points this far past the lane help the fit

    // A wall running alongside the user (test video Dec 12): it grazes one edge of the lane along a
    // long stretch, as a straight line. That is not "something in the way".
    private static final float WALL_LINE_STD_M = 0.07f;  // points lie on a line this straight (top view)
    private static final float WALL_MIN_SPAN_M = 0.6f;   // ...over at least this much distance ahead
    private static final float WALL_MAX_SLOPE = 0.47f;   // tan(25 deg): roughly along the walking direction
    private static final float WALL_NEAR_M = 0.5f;       // check where the wall is this far ahead
    private static final float BODY_HALF_M = 0.20f;      // half the user's shoulder width

    // Lateral occupancy across lane + side zones, for finding a gap the body fits through.
    private static final float LAT_BIN_M = 0.05f;
    private static final int LAT_BINS = (int) Math.round(2 * (NavigationAdvisor.HALF_LANE_M + NavigationAdvisor.SIDE_LANE_M) / LAT_BIN_M);
    private static final int LAT_BIN_MIN_POINTS = 4;        // fewer = noise
    private static final float BODY_GAP_M = 0.55f;          // shoulders + a little margin
    private final int[] latHist = new int[LAT_BINS];
    private final int[] latFloor = new int[LAT_BINS];
    // The camera can't see the floor right beside the body, so a gap only counts where floor was
    // actually seen (virtual-room test N07: the unseen strip next to the user looked "free" and the
    // app said "go left" into a wall). Look a bit farther than the lane so the sides are in view.
    private static final float SIDE_LOOK_M = 2.5f;
    private static final int LAT_FLOOR_MIN_POINTS = 3;

    /**
     * Width (metres) of the free strip next to the user on one side: from the middle bin outwards,
     * skip the obstacle that is in the lane, then count free bins up to the next occupied one (or
     * the edge of what is checked).
     */
    private float gapFrom(int start, int dir) {
        int i = start;
        int laneEdge = dir < 0 ? (int) (NavigationAdvisor.SIDE_LANE_M / LAT_BIN_M) : LAT_BINS - 1 - (int) (NavigationAdvisor.SIDE_LANE_M / LAT_BIN_M);
        // skip the obstacle in the lane (only within the lane: a wall beyond it is not "the obstacle")
        while (i >= 0 && i < LAT_BINS && latHist[i] >= LAT_BIN_MIN_POINTS && (dir < 0 ? i >= laneEdge : i <= laneEdge)) i += dir;
        int run = 0;
        while (i >= 0 && i < LAT_BINS && latHist[i] < LAT_BIN_MIN_POINTS && latFloor[i] >= LAT_FLOOR_MIN_POINTS) { run++; i += dir; }
        return run * LAT_BIN_M;
    }

    private static final byte KIND_OBSTACLE = 1;
    private static final byte KIND_CENTRE = 2;
    private static final byte KIND_DROP = 3;

    Scene process(FrameData d) {
        Scene s = new Scene();
        s.fromDepth = true;
        int dw = d.depthWidth, dh = d.depthHeight;
        int n = dw * dh;
        if (ptU.length < n) {
            ptU = new float[n]; ptV = new float[n]; ptFwd = new float[n]; ptLat = new float[n]; ptRel = new float[n];
            ptX = new float[n]; ptY = new float[n]; ptKind = new byte[n];
            centreFwd = new float[n]; centreH = new float[n]; centreLat = new float[n]; tmpSort = new float[n];
            wallFwd = new float[n]; wallLat = new float[n];
            sideFwdL = new float[n]; sideLatL = new float[n]; sideFwdR = new float[n]; sideLatR = new float[n];
        }
        ptCount = 0;

        float[] m = d.pose;
        float camX = m[12], camY = m[13], camZ = m[14];
        float fx3 = -m[8], fz3 = -m[10];
        float hn = (float) Math.sqrt(fx3 * fx3 + fz3 * fz3);
        if (hn < 0.2f) return s;                       // pointing straight down/up: no "ahead"
        float fwdX = fx3 / hn, fwdZ = fz3 / hn;
        float rightX = -fwdZ, rightZ = fwdX;
        s.hasPose = true;
        s.camX = camX; s.camZ = camZ; s.fwdX = fwdX; s.fwdZ = fwdZ;

        // ---- pass 1: trusted depth pixels -> points; floor histogram ----
        Arrays.fill(hist, 0);
        int histTotal = 0;
        for (int v = 0; v < dh; v++) {
            float tv = (v + 0.5f) / dh;
            float ny = (tv * d.texH - d.texCy) / d.texFy;
            for (int u = 0; u < dw; u++) {
                int idx = v * dw + u;
                int mm = d.depth[idx] & 0xFFFF;
                if (mm == 0) continue;
                if (d.hasConfidence && (d.confidence[idx] & 0xFF) < MIN_CONFIDENCE) continue;
                float z = mm / 1000f;
                float tu = (u + 0.5f) / dw;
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
                float rel = wy - camY;
                int k = ptCount++;
                ptU[k] = tu; ptV[k] = tv; ptFwd[k] = fwd; ptLat[k] = lat; ptRel[k] = rel;
                if (fwd <= 2.5f && Math.abs(lat) <= 1.0f && rel >= HIST_LO && rel < HIST_LO + HIST_N * HIST_BIN) {
                    // clamp: float rounding can give HIST_N at the top edge (crashed in the simulator)
                    hist[Math.min(HIST_N - 1, (int) ((rel - HIST_LO) / HIST_BIN))]++;
                    histTotal++;
                }
            }
        }

        float floorRel = estimateFloor(histTotal, Float.isNaN(d.floorY) ? Float.NaN : d.floorY - camY);
        s.floorMeasured = !Float.isNaN(floorRel);
        if (Float.isNaN(floorRel)) floorRel = -DEFAULT_CAMERA_HEIGHT_M;

        // ---- pass 2: classify ----
        float half = NavigationAdvisor.HALF_LANE_M;
        float side = NavigationAdvisor.SIDE_LANE_M;
        float range = NavigationAdvisor.RANGE_M;
        int centre = 0, left = 0, right = 0, laneTotal = 0, leftTotal = 0, rightTotal = 0;
        int nSideL = 0, nSideR = 0;
        java.util.Arrays.fill(latHist, 0);
        java.util.Arrays.fill(latFloor, 0);
        float latSum = 0f, latMin = Float.POSITIVE_INFINITY, latMax = Float.NEGATIVE_INFINITY;
        int[] bandFloor = new int[BANDS], bandBelow = new int[BANDS], bandAll = new int[BANDS];
        boolean feedMap = map != null && s.floorMeasured;
        if (map != null) map.beginFrame(camX, camZ, Clock.now());

        for (int k = 0; k < ptCount; k++) {
            float fwd = ptFwd[k], lat = ptLat[k];
            float h = ptRel[k] - floorRel;
            boolean inLane = lat >= -half && lat <= half;
            boolean inLeft = lat < -half && lat >= -half - side;
            boolean inRight = lat > half && lat <= half + side;
            byte kind = 0;
            if (fwd <= range) {
                if (inLane) laneTotal++;
                else if (inLeft) leftTotal++;
                else if (inRight) rightTotal++;
            }
            if (fwd <= SIDE_LOOK_M && lat >= -half - side && lat < half + side) {
                int lb = Math.min(LAT_BINS - 1, (int) ((lat + half + side) / LAT_BIN_M));
                if (h > OBSTACLE_MIN_HEIGHT_M && h < OBSTACLE_MAX_HEIGHT_M) latHist[lb]++;
                else if (Math.abs(h) <= FLOOR_BAND_M) latFloor[lb]++;
            }
            if (h > OBSTACLE_MIN_HEIGHT_M && h < OBSTACLE_MAX_HEIGHT_M) {
                kind = KIND_OBSTACLE;
                if (fwd <= range) {
                    if (inLane) {
                        kind = KIND_CENTRE;
                        centreH[centre] = h;
                        centreLat[centre] = lat;
                        centreFwd[centre++] = fwd;
                        latSum += lat;
                        if (lat < latMin) latMin = lat;
                        if (lat > latMax) latMax = lat;
                    } else if (inLeft) {
                        left++;
                        if (lat >= -half - WALL_SIDE_BAND_M) { sideFwdL[nSideL] = fwd; sideLatL[nSideL++] = lat; }
                    } else if (inRight) {
                        right++;
                        if (lat <= half + WALL_SIDE_BAND_M) { sideFwdR[nSideR] = fwd; sideLatR[nSideR++] = lat; }
                    }
                }
            }
            if (feedMap && fwd <= MAP_RANGE_M) {
                float wx = camX + fwd * fwdX + lat * rightX, wz = camZ + fwd * fwdZ + lat * rightZ;
                if (h > OBSTACLE_MIN_HEIGHT_M && h < OBSTACLE_MAX_HEIGHT_M) map.addObstacle(wx, wz);
                else if (Math.abs(h) <= FLOOR_BAND_M) map.addFloor(wx, wz);
            }
            if (inLane && fwd >= BAND_START_M && fwd < BAND_START_M + BANDS * BAND_M) {
                int b = (int) ((fwd - BAND_START_M) / BAND_M);
                bandAll[b]++;
                if (Math.abs(h) <= FLOOR_BAND_M) bandFloor[b]++;
                else if (h < -BELOW_M) bandBelow[b]++;
            }
            ptKind[k] = kind;
        }

        if (map != null) map.endFrame();                   // this frame's votes count for the planner now

        // ---- wall alongside or at a shallow angle (not blocking) ----
        // Dec 12 tests: walking next to a wall that is straight or slightly angled towards the
        // user gave "Stop" / "Obstacle, go left". Such a wall is a straight line in top view,
        // roughly along the walking direction. Fit lateral = a + b * forward to the lane points.
        if (centre >= MIN_BLOCK_POINTS) {
            // The wall usually carries on beside the lane: fit the line through the lane points
            // plus the side points on the same side, so a wall that only just touches the lane
            // edge still shows its full length.
            float ml0 = latSum / centre;
            int wallSide = ml0 > 0 ? 1 : -1;
            int nw = 0;
            for (int i = 0; i < centre; i++) { wallFwd[nw] = centreFwd[i]; wallLat[nw++] = centreLat[i]; }
            int ns = wallSide > 0 ? nSideR : nSideL;
            float[] sf0 = wallSide > 0 ? sideFwdR : sideFwdL, sl0 = wallSide > 0 ? sideLatR : sideLatL;
            for (int i = 0; i < ns; i++) { wallFwd[nw] = sf0[i]; wallLat[nw++] = sl0[i]; }
            double sf = 0, sl = 0, sff = 0, sfl = 0;
            for (int i = 0; i < nw; i++) {
                sf += wallFwd[i]; sl += wallLat[i];
                sff += wallFwd[i] * wallFwd[i]; sfl += wallFwd[i] * wallLat[i];
            }
            double mf = sf / nw, ml = sl / nw;
            double varF = sff / nw - mf * mf;
            System.arraycopy(wallFwd, 0, tmpSort, 0, nw);
            Arrays.sort(tmpSort, 0, nw);
            float span = tmpSort[(int) (nw * 0.9f)] - tmpSort[nw / 10];
            if (varF > 1e-4 && span > WALL_MIN_SPAN_M) {
                double b = (sfl / nw - mf * ml) / varF;
                double a = ml - b * mf;
                double res = 0;
                for (int i = 0; i < nw; i++) {
                    double e = wallLat[i] - (a + b * wallFwd[i]);
                    res += e * e;
                }
                res = Math.sqrt(res / nw);
                double latNear = a + b * WALL_NEAR_M;          // where the wall is just ahead of the user
                boolean shallow = Math.abs(b) < WALL_MAX_SLOPE;  // within ~25 degrees of the walking direction
                boolean clearOfBody = wallSide * latNear > BODY_HALF_M;
                if (res < WALL_LINE_STD_M && shallow && clearOfBody) {
                    s.wallAlongside = wallSide;
                    // Converging: by the end of the lane the wall reaches the body's path.
                    double latFar = a + b * NavigationAdvisor.RANGE_M;
                    s.wallConverging = wallSide * latFar < BODY_HALF_M;
                    for (int k = 0; k < ptCount; k++) if (ptKind[k] == KIND_CENTRE) ptKind[k] = KIND_OBSTACLE;
                    centre = 0;                                // not blocking the lane
                }
            }
        }

        // ---- blocked lane ----
        if (centre >= MIN_BLOCK_POINTS && centre >= MIN_BLOCK_SHARE * laneTotal) {
            s.centreBlocked = true;
            Arrays.sort(centreFwd, 0, centre);
            s.nearestM = centreFwd[centre / 10];            // near part of the obstacle, robust to strays
            s.nearestLateralM = latSum / centre;
            boolean spansLane = latMax - latMin > 1.6f * half;
            Arrays.sort(centreH, 0, centre);
            float tallest = centreH[Math.min(centre - 1, (int) (centre * 0.9f))];
            // A real step is one edge right across the lane at one distance. Two low things at the
            // two sides (a bed frame and a stool leg, Dec 12 test) are not a step.
            int[] latBins = new int[5];
            for (int i = 0; i < centre; i++) {
                int bin = (int) ((centreLat[i] + half) / (2f * half) * 5f);
                latBins[Math.max(0, Math.min(4, bin))]++;
            }
            boolean continuous = true;
            for (int c : latBins) if (c < Math.max(3, centre / 20)) { continuous = false; break; }
            float fwdSpread = centreFwd[(int) (centre * 0.9f)] - centreFwd[centre / 10];
            s.stepUp = spansLane && continuous && fwdSpread < 0.35f && tallest < STEP_MAX_HEIGHT_M;
            boolean leftBlocked = left >= MIN_BLOCK_POINTS && left >= MIN_BLOCK_SHARE * leftTotal;
            boolean rightBlocked = right >= MIN_BLOCK_POINTS && right >= MIN_BLOCK_SHARE * rightTotal;
            s.wallLike = !s.stepUp && spansLane && leftBlocked && rightBlocked;
        }
        // Is there a body-wide gap on each side? Virtual-room test N07: a person in the middle of a
        // 2 m corridor gave "Stop" because each side zone also contained a corridor wall, although
        // 78 cm was free on both sides. Look for a free strip at least BODY_GAP_M wide instead.
        // The gap must be the one next to the user: scanning out from the middle, past the obstacle
        // itself, up to the first thing beyond it. Empty space behind a wall is not a way through
        // (virtual-room test N04: "go left" towards a wall because nothing was seen beyond it).
        s.leftFree = gapFrom(LAT_BINS / 2 - 1, -1) >= BODY_GAP_M;
        s.rightFree = gapFrom(LAT_BINS / 2, 1) >= BODY_GAP_M;

        // ---- floor continuity / drop-off: floor first, then the floor gone for 3+ bands ----
        int floorBands = 0, lastFloorBand = -1, run = 0, dropBand = -1, hidden = 0;
        boolean unbroken = true;
        float floorRunTo = 0f;
        for (int b = 0; b < BANDS; b++) {
            // Right past an edge the floor below is hidden by the edge itself. Hidden bands after the
            // floor count towards the drop once points below floor level show up behind them
            // (virtual-room test R12: looking into an open drain only its far inside wall is seen).
            if (bandAll[b] < MIN_BAND_POINTS) { if (lastFloorBand < 0) run = 0; else hidden++; unbroken = false; continue; }
            boolean isFloor = bandFloor[b] >= 0.5f * bandAll[b];
            if (isFloor && unbroken) floorRunTo = BAND_START_M + (b + 1) * BAND_M; else if (!isFloor) unbroken = false;
            boolean isBelow = bandBelow[b] >= 0.5f * bandAll[b];
            if (isFloor) { floorBands++; lastFloorBand = b; run = 0; hidden = 0; }
            else if (isBelow && lastFloorBand >= 0) {
                run += 1 + hidden;
                hidden = 0;
                if (run >= DROP_BANDS_IN_ROW && dropBand < 0) dropBand = Math.max(lastFloorBand + 1, b - run + 1);
            } else { run = 0; hidden = 0; }
        }
        s.floorBandsSeen = floorBands;
        s.floorRunToM = floorRunTo;
        if (dropBand >= 0) {
            s.dropOff = true;
            s.dropM = BAND_START_M + dropBand * BAND_M;
        }

        // ---- points for the overlay ----
        float[] t2i = d.texToImage;
        float ox = t2i[0], oy = t2i[1];
        float axX = t2i[2] - ox, axY = t2i[3] - oy, ayX = t2i[4] - ox, ayY = t2i[5] - oy;
        int dropPts = 0;
        if (s.dropOff) {
            for (int k = 0; k < ptCount; k++) {
                if (ptLat[k] >= -half && ptLat[k] <= half && ptFwd[k] >= s.dropM && ptFwd[k] <= range
                        && ptRel[k] - floorRel < -BELOW_M) {
                    ptKind[k] = KIND_DROP;
                    dropPts++;
                }
            }
        }
        s.obstaclePts = new float[2 * centre];
        s.dropPts = new float[2 * dropPts];
        for (int k = 0; k < ptCount; k++) {
            float tu = ptU[k], tv = ptV[k];
            float xs = ox + tu * axX + tv * ayX;
            float ys = oy + tu * axY + tv * ayY;
            float[] up = toUpright(xs, ys, d.rotation);
            ptX[k] = up[0];
            ptY[k] = up[1];
            if (ptKind[k] == KIND_CENTRE && s.obstacleCount < centre) {
                s.obstaclePts[2 * s.obstacleCount] = up[0];
                s.obstaclePts[2 * s.obstacleCount + 1] = up[1];
                s.obstacleCount++;
            } else if (ptKind[k] == KIND_DROP && s.dropCount < dropPts) {
                s.dropPts[2 * s.dropCount] = up[0];
                s.dropPts[2 * s.dropCount + 1] = up[1];
                s.dropCount++;
            }
        }
        return s;
    }

    /**
     * Floor height relative to the camera: the 6 cm slice that the most depth points share
     * (the phone looks down, so most of what it sees is floor), smoothed over frames.
     * ARCore's plane is used only if it agrees, or if depth can't tell.
     */
    private float estimateFloor(int histTotal, float planeRel) {
        // The phone is strapped to the chest, so the floor sits at a nearly fixed height below
        // the camera (it moves with the user, even on stairs). Once found, the floor is locked
        // and only fine-tuned. Dec 12 test: walking up to the bed, the mattress filled the view,
        // became "the most common height", was taken for the floor and the bed was never flagged.
        long now = Clock.now();
        int modeStart = bestSlice(0, HIST_N);
        int modeCount = sliceCount(modeStart);
        float mode = modeStart < 0 || modeCount < 40 || modeCount < 0.15f * histTotal
                ? Float.NaN : sliceHeight(modeStart);

        float measured = Float.NaN;
        if (Float.isNaN(floorLocked)) {
            // First lock: the floor is the LOWEST real surface in view, not the most common one
            // (a tall user facing a low bed sees more mattress than floor: virtual-room sweep).
            // It must also be well below the camera and steady for a few frames.
            int lowStart = -1;
            // "real" = a good share of what the most common surface has, so the noisy low tail of
            // a far, shiny floor doesn't count
            int need = Math.max(25, Math.max((int) (0.05f * histTotal), (int) (0.35f * modeCount)));
            for (int i = 0; i + 2 < HIST_N; i++) {
                if (sliceCount(i) >= need) {
                    // take the best slice in this neighbourhood, not its lower edge
                    int b = bestSlice(i, Math.min(HIST_N, i + 5));
                    lowStart = b;
                    break;
                }
            }
            float lowest = lowStart < 0 ? Float.NaN : sliceHeight(lowStart);
            // With a remembered camera height, only a surface near it can be the floor; if none is
            // in view (standing right at the bed), start from the remembered height.
            if (!Float.isNaN(floorPrior)) {
                int lo = Math.max(0, (int) ((floorPrior - PRIOR_TOLERANCE_M - HIST_LO) / HIST_BIN));
                int hi = Math.min(HIST_N, (int) ((floorPrior + PRIOR_TOLERANCE_M - HIST_LO) / HIST_BIN) + 1);
                int near = bestSlice(lo, hi);
                lowest = near >= 0 && sliceCount(near) >= 20 ? sliceHeight(near) : Float.NaN;
                if (Float.isNaN(lowest)) {
                    floorRelSmoothed = floorPrior;
                    return floorPrior;
                }
            }
            if (!Float.isNaN(lowest) && lowest <= -MIN_CAMERA_HEIGHT_M && lowest >= -MAX_CAMERA_HEIGHT_M) {
                if (!Float.isNaN(lockCandidate) && Math.abs(lowest - lockCandidate) < 0.06f) lockFrames++;
                else { lockCandidate = lowest; lockFrames = 1; }
                measured = lowest;
                if (lockFrames >= LOCK_FRAMES) floorLocked = lowest;
            }
        } else {
            // Locked: only look for the floor near where it was.
            int lo = Math.max(0, (int) ((floorLocked - FLOOR_TRACK_M - HIST_LO) / HIST_BIN));
            int hi = Math.min(HIST_N, (int) ((floorLocked + FLOOR_TRACK_M - HIST_LO) / HIST_BIN) + 1);
            int near = bestSlice(lo, hi);
            if (near >= 0 && sliceCount(near) >= 20) {
                measured = sliceHeight(near);
                floorLocked = 0.9f * floorLocked + 0.1f * measured;
            }
            // If a clearly LOWER floor keeps showing up, the lock was wrong (started on a table).
            if (!Float.isNaN(mode) && mode < floorLocked - 0.12f && mode >= -MAX_CAMERA_HEIGHT_M) {
                if (lowerSince == 0) lowerSince = now;
                else if (now - lowerSince > RELOCK_MS) { floorLocked = mode; measured = mode; lowerSince = 0; }
            } else {
                lowerSince = 0;
            }
            if (Float.isNaN(measured)) {
                // Floor not in view (e.g. right up against the bed): keep the locked height.
                floorRelSmoothed = floorLocked;
                return floorLocked;
            }
        }

        float f;
        if (!Float.isNaN(measured)) {
            f = !Float.isNaN(planeRel) && Math.abs(planeRel - measured) < 0.06f ? (measured + planeRel) / 2f : measured;
        } else if (!Float.isNaN(floorRelSmoothed)) {
            f = floorRelSmoothed;                          // keep the last good value
        } else {
            f = planeRel;                                  // may be NaN
        }
        if (!Float.isNaN(f)) {
            floorRelSmoothed = Float.isNaN(floorRelSmoothed) ? f : 0.7f * floorRelSmoothed + 0.3f * f;
        }
        return floorRelSmoothed;
    }

    private int bestSlice(int lo, int hi) {
        int bestStart = -1, best = 0;
        for (int i = lo; i + 2 < hi; i++) {
            int c = hist[i] + hist[i + 1] + hist[i + 2];
            if (c > best) { best = c; bestStart = i; }
        }
        return bestStart;
    }

    private int sliceCount(int start) {
        return start < 0 ? 0 : hist[start] + hist[start + 1] + hist[start + 2];
    }

    private float sliceHeight(int start) {
        float sum = 0f;
        int n = 0;
        for (int i = start; i < start + 3; i++) { sum += hist[i] * (HIST_LO + (i + 0.5f) * HIST_BIN); n += hist[i]; }
        return n == 0 ? Float.NaN : sum / n;
    }

    /**
     * Gives each detection a distance (median of the depth points inside its box) and names the
     * thing blocking the lane after the detection that covers most of it.
     */
    void label(Scene s, List<Detection> detections) {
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
            case 90: return new float[]{1f - ys, xs};
            case 180: return new float[]{1f - xs, 1f - ys};
            case 270: return new float[]{ys, 1f - xs};
            default: return new float[]{xs, ys};
        }
    }

    /** Inverse of {@link #toUpright}. */
    static float[] toSensor(float xu, float yu, int rotation) {
        switch (rotation) {
            case 90: return new float[]{yu, 1f - xu};
            case 180: return new float[]{1f - xu, 1f - yu};
            case 270: return new float[]{1f - yu, xu};
            default: return new float[]{xu, yu};
        }
    }
}
