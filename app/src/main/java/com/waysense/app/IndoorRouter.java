package com.waysense.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Finds a way between two points along the walked paths of an {@link IndoorMap}: the recorded
 * paths become a graph (consecutive points joined; points of different paths joined where they
 * pass within JOIN_M of each other), searched with Dijkstra. Plain Java.
 */
final class IndoorRouter {

    static final float JOIN_M = 0.8f;          // paths this close are treated as connected
    static final float MAX_START_M = 2.5f;     // user must be this close to some recorded path
    static final float REJOIN_M = 1.2f;        // when re-planning: short hops only (walls aren't on the map)
    static final float MAX_GOAL_M = 3.0f;      // a place must be this close to a path

    static final class Route {
        final List<float[]> points;            // map frame, from the user to the place
        final float lengthM;
        Route(List<float[]> points) {
            this.points = points;
            float l = 0;
            for (int i = 1; i < points.size(); i++) l += dist(points.get(i - 1), points.get(i));
            lengthM = l;
        }
    }

    /** Route from (x, z) to the place, or null with the reason in {@code why[0]}. */
    static Route plan(IndoorMap map, float x, float z, IndoorMap.Place goal, String[] why) {
        return plan(map, x, z, goal, why, MAX_START_M);
    }

    static Route plan(IndoorMap map, float x, float z, IndoorMap.Place goal, String[] why, float maxStart) {
        List<float[]> nodes = new ArrayList<>();
        List<int[]> pathRanges = new ArrayList<>();
        for (List<float[]> p : map.paths) {
            int start = nodes.size();
            nodes.addAll(p);
            pathRanges.add(new int[]{start, nodes.size()});
        }
        int n = nodes.size();
        if (n < 2) { why[0] = "No routes are recorded yet."; return null; }
        List<List<int[]>> adj = new ArrayList<>();             // {to, cm}
        for (int i = 0; i < n; i++) adj.add(new ArrayList<>());
        for (int[] r : pathRanges) {
            for (int i = r[0]; i + 1 < r[1]; i++) link(adj, nodes, i, i + 1);
        }
        for (int a = 0; a < pathRanges.size(); a++) {
            int[] ra = pathRanges.get(a);
            for (int b = a; b < pathRanges.size(); b++) {
                int[] rb = pathRanges.get(b);
                for (int i = ra[0]; i < ra[1]; i++) {
                    for (int j = rb[0]; j < rb[1]; j++) {
                        if (a == b && Math.abs(i - j) <= 2) continue;
                        if (dist(nodes.get(i), nodes.get(j)) < JOIN_M) link(adj, nodes, i, j);
                    }
                }
            }
        }
        float[] here = {x, z};
        float[] there = {goal.x, goal.z};
        int g = nearest(nodes, there);
        if (dist(nodes.get(g), there) > MAX_GOAL_M) {
            why[0] = goal.name + " is not on a recorded route.";
            return null;
        }
        // distances to the goal from every node, then join the route where walking there and on
        // is shortest (not just the nearest point, which may be behind the user)
        int[] toGoal = new int[n];
        int[] next = new int[n];
        Arrays.fill(toGoal, Integer.MAX_VALUE);
        Arrays.fill(next, -1);
        toGoal[g] = 0;
        PriorityQueue<int[]> q = new PriorityQueue<>((u, v) -> Integer.compare(u[1], v[1]));
        q.add(new int[]{g, 0});
        while (!q.isEmpty()) {
            int[] cur = q.poll();
            if (cur[1] > toGoal[cur[0]]) continue;
            for (int[] e : adj.get(cur[0])) {
                int nd = cur[1] + e[1];
                if (nd < toGoal[e[0]]) { toGoal[e[0]] = nd; next[e[0]] = cur[0]; q.add(new int[]{e[0], nd}); }
            }
        }
        int s = -1;
        float best = Float.MAX_VALUE, nearestD = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float d = dist(nodes.get(i), here);
            nearestD = Math.min(nearestD, d);
            if (d > maxStart || toGoal[i] == Integer.MAX_VALUE) continue;
            float cost = 3f * d + toGoal[i] / 100f;          // off-route metres count extra (could be a wall)
            if (cost < best) { best = cost; s = i; }
        }
        if (s < 0) {
            why[0] = nearestD > maxStart ? "You are not near a recorded route."
                    : "The recorded routes don't connect to " + goal.name + ".";
            return null;
        }
        List<float[]> route = new ArrayList<>();
        route.add(here);
        for (int v = s; v != -1; v = next[v]) route.add(nodes.get(v));
        route.add(there);
        return new Route(simplify(route, 0.15f));
    }

    private static void link(List<List<int[]>> adj, List<float[]> nodes, int i, int j) {
        int cm = Math.max(1, Math.round(100 * dist(nodes.get(i), nodes.get(j))));
        adj.get(i).add(new int[]{j, cm});
        adj.get(j).add(new int[]{i, cm});
    }

    private static int nearest(List<float[]> nodes, float[] p) {
        int bi = 0;
        float bd = Float.MAX_VALUE;
        for (int i = 0; i < nodes.size(); i++) {
            float d = dist(nodes.get(i), p);
            if (d < bd) { bd = d; bi = i; }
        }
        return bi;
    }

    /** Douglas-Peucker: drop points within tol of the straight line. */
    static List<float[]> simplify(List<float[]> pts, float tol) {
        if (pts.size() < 3) return new ArrayList<>(pts);
        boolean[] keep = new boolean[pts.size()];
        keep[0] = keep[pts.size() - 1] = true;
        dp(pts, 0, pts.size() - 1, tol, keep);
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) if (keep[i]) out.add(pts.get(i));
        return out;
    }

    private static void dp(List<float[]> p, int a, int b, float tol, boolean[] keep) {
        if (b <= a + 1) return;
        float[] A = p.get(a), B = p.get(b);
        float dx = B[0] - A[0], dz = B[1] - A[1];
        float len = (float) Math.hypot(dx, dz);
        int idx = -1;
        float maxD = 0;
        for (int i = a + 1; i < b; i++) {
            float[] P = p.get(i);
            float d = len < 1e-6f ? dist(A, P) : Math.abs(dx * (A[1] - P[1]) - dz * (A[0] - P[0])) / len;
            if (d > maxD) { maxD = d; idx = i; }
        }
        if (maxD > tol) {
            keep[idx] = true;
            dp(p, a, idx, tol, keep);
            dp(p, idx, b, tol, keep);
        }
    }

    static float dist(float[] a, float[] b) { return (float) Math.hypot(a[0] - b[0], a[1] - b[1]); }

    private IndoorRouter() {}
}
