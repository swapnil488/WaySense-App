package com.waysense.app;

/**
 * Picks the way to walk from the remembered floor map instead of reacting to one frame.
 *
 * For headings from 70° left to 70° right it walks a 0.6 m wide corridor across the map and
 * measures how far it stays clear (up to 4 m). The best heading is the one with the longest clear
 * walkway, slightly preferring straight ahead and strongly preferring the route already chosen,
 * so the user isn't sent left, then right, then left again.
 */
final class PathPlanner {

    static final float LOOK_M = 4.0f;
    // Half the corridor the body needs. 0.3 m plus 10 cm map cells made a wall 45 cm to the side
    // look like it was in the way (virtual-room test 03).
    private static final float HALF_WIDTH_M = 0.25f;
    private static final float SIDE_HINT_M = 0.15f;   // tie-break towards the side away from the obstacle
    private static final float START_M = 0.3f;              // ignore the user's own body
    private static final float STEP_M = 0.1f;
    private static final int MAX_DEG = 70, STEP_DEG = 10;
    private static final float STRAIGHT_BONUS_PER_DEG = 0.008f;  // 0.8 m of clear way per 100°
    private static final float KEEP_ROUTE_M = 0.6f;              // switch route only if this much better
    // Virtual-room tests N01/N07: the planner chose floor it had already walked over (back the way
    // the user came) because it was "most open". More than ~2.5 m of clear way doesn't matter for
    // the next steps, and ways turning away from where the user has been heading cost extra.
    private static final float CLEAR_CAP_M = 2.5f;
    private static final float OFF_TRAVEL_PER_DEG = 0.03f;     // only beyond FREE_TURN_DEG off the walking direction
    private static final float FREE_TURN_DEG = 75f;            // corners (up to ~90 deg incl. the 70 deg max look) stay cheap
    private float travelX = Float.NaN, travelZ;                  // smoothed walking direction (world)
    private volatile float goalX = Float.NaN, goalZ;             // Indoor route: where the way goes (world, unit)
    private static final float GOAL_PER_DEG = 0.02f;            // ~0.9 m of score for 45 deg off the route

    /** Indoor mode: prefer ways that follow the recorded route (NaN to clear). */
    void setGoal(float x, float z) { goalX = x; goalZ = z; }

    static final class Plan {
        final float deg;              // chosen heading, + = right of where the user faces
        final float clearM;           // clear walkway along it
        final float straightClearM;   // clear walkway straight ahead
        final float[] clearByDeg;     // for the mini-map, index = (deg + MAX_DEG) / STEP_DEG
        /** The first stretch of the chosen way is floor actually seen, not just unknown space. */
        boolean seenFree;

        Plan(float deg, float clearM, float straightClearM, float[] clearByDeg) {
            this.deg = deg;
            this.clearM = clearM;
            this.straightClearM = straightClearM;
            this.clearByDeg = clearByDeg;
        }
    }

    private float routeDeg = 0f;          // heading in the user's frame last time
    private float routeWorldX = Float.NaN, routeWorldZ;   // same route as a world direction

    Plan plan(OccupancyMap map, float camX, float camZ, float fwdX, float fwdZ) {
        return plan(map, camX, camZ, fwdX, fwdZ, 0);
    }

    /** @param sideHint +1 = obstacle is on the left so prefer right, -1 = prefer left, 0 = none */
    Plan plan(OccupancyMap map, float camX, float camZ, float fwdX, float fwdZ, int sideHint) {
        int n = 2 * MAX_DEG / STEP_DEG + 1;
        float[] clear = new float[n];
        blockOffset = 0f;
        for (int k = 0; k < n; k++) clear[k] = clearAlong(map, camX, camZ, fwdX, fwdZ, -MAX_DEG + k * STEP_DEG);
        float straight = clear[MAX_DEG / STEP_DEG];
        // No hint from this frame (e.g. an early "bear"): go round on the side away from where
        // the straight way is blocked in the map.
        if (sideHint == 0 && straight < LOOK_M && Math.abs(blockOffset) > 0.05f) sideHint = blockOffset < 0 ? 1 : -1;

        // Where does the previous route point now that the user may have turned?
        float keepDeg = routeDeg;
        if (!Float.isNaN(routeWorldX)) {
            float rightX = -fwdZ, rightZ = fwdX;
            float a = routeWorldX * fwdX + routeWorldZ * fwdZ;
            float b = routeWorldX * rightX + routeWorldZ * rightZ;
            keepDeg = (float) Math.toDegrees(Math.atan2(b, a));
        }

        if (Float.isNaN(travelX)) { travelX = fwdX; travelZ = fwdZ; }
        else {
            travelX = 0.97f * travelX + 0.03f * fwdX; travelZ = 0.97f * travelZ + 0.03f * fwdZ;
            float tn = (float) Math.hypot(travelX, travelZ);
            if (tn > 1e-3f) { travelX /= tn; travelZ /= tn; }
        }
        float travelDeg = (float) Math.toDegrees(Math.atan2(travelX * -fwdZ + travelZ * fwdX, travelX * fwdX + travelZ * fwdZ));
        if (Math.abs(travelDeg) > 100f) {
            // Turned round on the spot (Indoor test: leaving the bathroom, the old walking direction
            // pointed back into it and the plan steered towards the wall). Facing a new way is meant.
            travelX = fwdX; travelZ = fwdZ; travelDeg = 0f;
            routeWorldX = Float.NaN; keepDeg = 0f;
        }

        float gx = goalX, gz = goalZ;
        float goalDeg = Float.isNaN(gx) ? Float.NaN
                : (float) Math.toDegrees(Math.atan2(gx * -fwdZ + gz * fwdX, gx * fwdX + gz * fwdZ));
        int best = -1;
        float bestScore = -1e9f;
        for (int k = 0; k < n; k++) {
            float deg = -MAX_DEG + k * STEP_DEG;
            float s = Math.min(clear[k], CLEAR_CAP_M) - STRAIGHT_BONUS_PER_DEG * Math.abs(deg)
                    - OFF_TRAVEL_PER_DEG * Math.max(0f, Math.abs(deg - travelDeg) - FREE_TURN_DEG);
            // equal ways: go round the obstacle on its open side (virtual-room test 07: a chair
            // left of centre got "go left" because the left was simply checked first)
            if (sideHint != 0 && deg != 0 && Math.signum(deg) == sideHint) s += SIDE_HINT_M;
            if (!Float.isNaN(goalDeg)) s -= GOAL_PER_DEG * Math.max(0f, Math.abs(deg - goalDeg) - 10f);
            if (s > bestScore) { bestScore = s; best = k; }
        }
        float bestDeg = -MAX_DEG + best * STEP_DEG;

        // Stick with the old route while it is still nearly as good.
        if (Math.abs(keepDeg) <= MAX_DEG) {
            int kk = Math.round((keepDeg + MAX_DEG) / STEP_DEG);
            kk = Math.max(0, Math.min(n - 1, kk));
            float keepScore = Math.min(clear[kk], CLEAR_CAP_M) - STRAIGHT_BONUS_PER_DEG * Math.abs(keepDeg)
                    - OFF_TRAVEL_PER_DEG * Math.max(0f, Math.abs(keepDeg - travelDeg) - FREE_TURN_DEG);
            if (!Float.isNaN(goalDeg)) keepScore -= GOAL_PER_DEG * Math.max(0f, Math.abs(keepDeg - goalDeg) - 10f);
            if (keepScore >= bestScore - KEEP_ROUTE_M && clear[kk] >= 1.0f) {
                best = kk;
                bestDeg = -MAX_DEG + kk * STEP_DEG;
            }
        }

        routeDeg = bestDeg;
        double r = Math.toRadians(bestDeg);
        float rightX = -fwdZ, rightZ = fwdX;
        routeWorldX = (float) (fwdX * Math.cos(r) + rightX * Math.sin(r));
        routeWorldZ = (float) (fwdZ * Math.cos(r) + rightZ * Math.sin(r));
        Plan p = new Plan(bestDeg, clear[best], straight, clear);
        p.seenFree = seenFreeShare(map, camX, camZ, fwdX, fwdZ, bestDeg) >= 0.6f;
        return p;
    }

    void reset() {
        travelX = Float.NaN;
        routeDeg = 0f;
        routeWorldX = Float.NaN;
    }

    /** Share of the first 1.2 m of a way (body-wide) that the map has seen as floor. */
    private static float seenFreeShare(OccupancyMap map, float camX, float camZ, float fwdX, float fwdZ, float deg) {
        double r = Math.toRadians(deg);
        float rightX = -fwdZ, rightZ = fwdX;
        float dx = (float) (fwdX * Math.cos(r) + rightX * Math.sin(r));
        float dz = (float) (fwdZ * Math.cos(r) + rightZ * Math.sin(r));
        float px = -dz, pz = dx;
        int n = 0, free = 0;
        for (float s = START_M; s <= 1.2f; s += STEP_M) {
            for (float o = -HALF_WIDTH_M; o <= HALF_WIDTH_M + 1e-3f; o += 0.125f) {
                n++;
                if (map.at(camX + s * dx + o * px, camZ + s * dz + o * pz) < OccupancyMap.FREE) free++;
            }
        }
        return n == 0 ? 0f : free / (float) n;
    }

    private static float blockOffset;   // across-offset of what blocks the straight way (+ = right)

    private static float averageBlockedOffset(OccupancyMap map, float camX, float camZ, float dx, float dz,
                                              float px, float pz, float s) {
        float sum = 0f; int n = 0;
        for (float o = -HALF_WIDTH_M; o <= HALF_WIDTH_M + 1e-3f; o += 0.05f) {
            float wx = camX + s * dx + o * px, wz = camZ + s * dz + o * pz;
            if (map.at(wx, wz) > OccupancyMap.BLOCKED) { sum += o; n++; }
        }
        return n == 0 ? 0f : sum / n;
    }

    private static float clearAlong(OccupancyMap map, float camX, float camZ, float fwdX, float fwdZ, float deg) {
        double r = Math.toRadians(deg);
        float rightX = -fwdZ, rightZ = fwdX;
        float dx = (float) (fwdX * Math.cos(r) + rightX * Math.sin(r));
        float dz = (float) (fwdZ * Math.cos(r) + rightZ * Math.sin(r));
        float px = -dz, pz = dx;                                   // across the corridor
        for (float s = START_M; s <= LOOK_M; s += STEP_M) {
            for (float o = -HALF_WIDTH_M; o <= HALF_WIDTH_M + 1e-3f; o += 0.125f) {
                float wx = camX + s * dx + o * px, wz = camZ + s * dz + o * pz;
                if (map.at(wx, wz) > OccupancyMap.BLOCKED) {
                    if (deg == 0f) blockOffset = averageBlockedOffset(map, camX, camZ, dx, dz, px, pz, s);
                    return s;
                }
            }
        }
        return LOOK_M;
    }
}
