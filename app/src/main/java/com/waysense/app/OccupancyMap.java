package com.waysense.app;

/**
 * Short-term memory of the floor around the user: a top-down grid (10 cm cells, 12 m x 12 m)
 * in ARCore's world coordinates, which stay fixed while the user walks.
 *
 * Every frame, depth points sticking up from the floor make their cell more "blocked" and points
 * on the floor make it more "free". Evidence fades over about 15 s, so the map remembers
 * obstacles that have left the camera view (a chair just passed, a wall beside you) but forgets
 * people who walked away. The grid re-centres itself when the user nears its edge.
 *
 * Not thread-safe: updated and read on the analysis thread only.
 */
final class OccupancyMap {

    static final float CELL_M = 0.1f;
    static final int N = 120;                      // 12 m x 12 m
    // Tuned after the Dec 12 test: reflection specks were piling up as ghost obstacles, so an
    // obstacle needs more agreeing hits, seeing clear floor wipes it faster, and memory is ~10 s.
    private static final float FADE_S = 10f;
    private static final float OBSTACLE_HIT = 0.08f;
    private static final float FLOOR_HIT = 0.10f;
    static final float BLOCKED = 0.6f;             // score above this = blocked (≈8 net obstacle hits)
    static final float FREE = -0.2f;

    private final float[] score = new float[N * N];
    private float originX = Float.NaN, originZ;   // world position of cell (0,0)'s corner
    private long lastFadeMs;

    /** Call once per frame before adding points: fades old evidence and keeps the user central. */
    void beginFrame(float camX, float camZ, long nowMs) {
        if (Float.isNaN(originX)) {
            originX = camX - N * CELL_M / 2f;
            originZ = camZ - N * CELL_M / 2f;
            lastFadeMs = nowMs;
        }
        float dt = Math.min(1f, (nowMs - lastFadeMs) / 1000f);
        lastFadeMs = nowMs;
        if (dt > 0f) {
            float k = (float) Math.exp(-dt / FADE_S);
            for (int i = 0; i < score.length; i++) score[i] *= k;
        }
        // Re-centre when the user is more than 3 m from the middle.
        float cx = originX + N * CELL_M / 2f, cz = originZ + N * CELL_M / 2f;
        int sx = Math.round((camX - cx) / CELL_M), sz = Math.round((camZ - cz) / CELL_M);
        if (Math.abs(sx) * CELL_M > 3f || Math.abs(sz) * CELL_M > 3f) shift(sx, sz);
    }

    private void shift(int sx, int sz) {
        float[] old = score.clone();
        java.util.Arrays.fill(score, 0f);
        for (int j = 0; j < N; j++) {
            int oj = j + sz;
            if (oj < 0 || oj >= N) continue;
            for (int i = 0; i < N; i++) {
                int oi = i + sx;
                if (oi < 0 || oi >= N) continue;
                score[j * N + i] = old[oj * N + oi];
            }
        }
        originX += sx * CELL_M;
        originZ += sz * CELL_M;
    }

    void addObstacle(float wx, float wz) { add(wx, wz, OBSTACLE_HIT); }

    void addFloor(float wx, float wz) { add(wx, wz, -FLOOR_HIT); }

    private void add(float wx, float wz, float v) {
        int i = (int) Math.floor((wx - originX) / CELL_M), j = (int) Math.floor((wz - originZ) / CELL_M);
        if (i < 0 || j < 0 || i >= N || j >= N) return;
        int k = j * N + i;
        score[k] = Math.max(-1f, Math.min(1f, score[k] + v));
    }

    /** Evidence at a world point: > BLOCKED blocked, < FREE free, in between unknown. Outside the map = 0. */
    float at(float wx, float wz) {
        if (Float.isNaN(originX)) return 0f;
        int i = (int) Math.floor((wx - originX) / CELL_M), j = (int) Math.floor((wz - originZ) / CELL_M);
        if (i < 0 || j < 0 || i >= N || j >= N) return 0f;
        return score[j * N + i];
    }

    boolean isReady() { return !Float.isNaN(originX); }

    /** Forget everything (e.g. tracking lost: the world coordinates are no longer trustworthy). */
    void clear() {
        java.util.Arrays.fill(score, 0f);
        originX = Float.NaN;
    }

    /**
     * Copy of the map around the user, turned so the user's heading points up, for the mini-map.
     * out[r * size + c]: row 0 = farthest ahead, column 0 = left. Each cell spans CELL_M.
     */
    void snapshot(float camX, float camZ, float fwdX, float fwdZ, int size, float[] out) {
        float rightX = -fwdZ, rightZ = fwdX;
        int half = size / 2;
        for (int r = 0; r < size; r++) {
            float ahead = (size - 1 - r - half / 2f) * CELL_M;      // user sits a quarter up from the bottom
            for (int c = 0; c < size; c++) {
                float side = (c - half) * CELL_M;
                float wx = camX + ahead * fwdX + side * rightX;
                float wz = camZ + ahead * fwdZ + side * rightZ;
                out[r * size + c] = at(wx, wz);
            }
        }
    }
}
