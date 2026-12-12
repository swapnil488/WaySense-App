package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * A virtual room made of boxes, and a fake ARCore depth camera looking into it.
 * World axes match ARCore: +Y up, the user starts at the origin facing -Z. Units are metres.
 */
final class VirtualRoom {

    /** A box, optionally turned about the vertical axis. */
    static final class Box {
        final String name;
        final float cx, cy, cz, hx, hy, hz, yaw;   // centre, half sizes, turn (radians)
        final boolean glossy;                      // shiny floor: mirrors part of the depth
        final float cos, sin;

        Box(String name, float cx, float cy, float cz, float hx, float hy, float hz, float yaw, boolean glossy) {
            this.name = name; this.cx = cx; this.cy = cy; this.cz = cz;
            this.hx = hx; this.hy = hy; this.hz = hz; this.yaw = yaw; this.glossy = glossy;
            cos = (float) Math.cos(yaw); sin = (float) Math.sin(yaw);
        }

        /** Distance along the ray to the box, or +inf. Fills normalY with the hit face's world normal Y. */
        float hit(float ox, float oy, float oz, float dx, float dy, float dz, float[] normalY) {
            // into box space (undo the turn about Y)
            float px = ox - cx, py = oy - cy, pz = oz - cz;
            float lx = cos * px + sin * pz, lz = -sin * px + cos * pz;
            float ldx = cos * dx + sin * dz, ldz = -sin * dx + cos * dz;
            float tmin = 0f, tmax = Float.POSITIVE_INFINITY;
            int axis = -1;
            float[] o = {lx, py, lz}, d = {ldx, dy, ldz}, h = {hx, hy, hz};
            for (int a = 0; a < 3; a++) {
                if (Math.abs(d[a]) < 1e-9f) {
                    if (o[a] < -h[a] || o[a] > h[a]) return Float.POSITIVE_INFINITY;
                    continue;
                }
                float t1 = (-h[a] - o[a]) / d[a], t2 = (h[a] - o[a]) / d[a];
                if (t1 > t2) { float tt = t1; t1 = t2; t2 = tt; }
                if (t1 > tmin) { tmin = t1; axis = a; }
                if (t2 < tmax) tmax = t2;
                if (tmin > tmax) return Float.POSITIVE_INFINITY;
            }
            if (axis < 0 || tmin <= 1e-4f) return Float.POSITIVE_INFINITY;   // started inside
            normalY[0] = axis == 1 ? (dy < 0 ? 1f : -1f) : 0f;
            return tmin;
        }
    }

    final List<Box> boxes = new ArrayList<>();
    final String title;

    VirtualRoom(String title) { this.title = title; }

    VirtualRoom box(String name, float x1, float y1, float z1, float x2, float y2, float z2) {
        boxes.add(new Box(name, (x1 + x2) / 2, (y1 + y2) / 2, (z1 + z2) / 2,
                Math.abs(x2 - x1) / 2, Math.abs(y2 - y1) / 2, Math.abs(z2 - z1) / 2, 0f, false));
        return this;
    }

    /** Floor slab whose top is at height y. */
    VirtualRoom floor(float x1, float z1, float x2, float z2, float y, boolean glossy) {
        boxes.add(new Box(glossy ? "floor (shiny)" : "floor", (x1 + x2) / 2, y - 0.05f, (z1 + z2) / 2,
                Math.abs(x2 - x1) / 2, 0.05f, Math.abs(z2 - z1) / 2, 0f, glossy));
        return this;
    }

    /** A wall from (x1,z1) to (x2,z2), any direction, 10 cm thick. */
    VirtualRoom wall(String name, float x1, float z1, float x2, float z2, float height) {
        float len = (float) Math.hypot(x2 - x1, z2 - z1);
        // Box x-axis runs along the wall: local x = cos*wx + sin*wz must follow (x2-x1, z2-z1).
        float yaw = (float) Math.atan2(z2 - z1, x2 - x1);
        boxes.add(new Box(name, (x1 + x2) / 2, height / 2, (z1 + z2) / 2, len / 2, height / 2, 0.05f, yaw, false));
        return this;
    }

    /** Chest-mounted phone camera that produces ARCore-like raw depth + confidence. */
    static final class Camera {
        static final int W = 120, H = 160;                 // portrait raw-depth image
        static final float F = 125.6f;                     // ~51 x 65 degree field of view
        final Random rnd;
        final float noise;                                 // 1 = ARCore-like noise
        Camera(long seed, float noise) { rnd = new Random(seed); this.noise = noise; }

        void render(VirtualRoom room, float x, float y, float z, float yawDeg, float pitchDownDeg,
                    float rollDeg, FrameData fd) {
            fd.hasDepth = true;
            fd.hasConfidence = true;
            fd.tracking = true;
            fd.depthWidth = W; fd.depthHeight = H;
            fd.texW = W; fd.texH = H; fd.texFx = F; fd.texFy = F; fd.texCx = W / 2f; fd.texCy = H / 2f;
            if (fd.depth.length != W * H) { fd.depth = new short[W * H]; fd.confidence = new byte[W * H]; }
            fd.floorY = Float.NaN;                         // no ARCore plane: depth only (worst case)
            // depth texture and camera image cover the same view here: identity mapping
            fd.texToImage[0] = 0; fd.texToImage[1] = 0; fd.texToImage[2] = 1; fd.texToImage[3] = 0;
            fd.texToImage[4] = 0; fd.texToImage[5] = 1;

            double yaw = Math.toRadians(yawDeg), p = Math.toRadians(pitchDownDeg), r = Math.toRadians(rollDeg);
            // forward, right, up (world)
            float fx = (float) (Math.sin(yaw) * Math.cos(p)), fy = (float) -Math.sin(p), fz = (float) (-Math.cos(yaw) * Math.cos(p));
            float rx0 = (float) Math.cos(yaw), rz0 = (float) Math.sin(yaw);
            float ux0 = rz0 * fz * 0 + (0 * fz - 0 * fy), uy0 = 0, uz0 = 0;
            // up = right x forward
            ux0 = 0 * fz - rz0 * fy; uy0 = rz0 * fx - rx0 * fz; uz0 = rx0 * fy - 0 * fx;
            // roll about the forward axis
            float cr = (float) Math.cos(r), sr = (float) Math.sin(r);
            float rx = cr * rx0 + sr * ux0, ry = sr * uy0, rz = cr * rz0 + sr * uz0;
            float ux = -sr * rx0 + cr * ux0, uy = cr * uy0, uz = -sr * rz0 + cr * uz0;
            float[] m = fd.pose;
            m[0] = rx; m[1] = ry; m[2] = rz; m[3] = 0;
            m[4] = ux; m[5] = uy; m[6] = uz; m[7] = 0;
            m[8] = -fx; m[9] = -fy; m[10] = -fz; m[11] = 0;
            m[12] = x; m[13] = y; m[14] = z; m[15] = 1;

            float[] ny = new float[1];
            for (int v = 0; v < H; v++) {
                float cy = -((v + 0.5f) - H / 2f) / F;          // camera up component
                for (int u = 0; u < W; u++) {
                    float cx = ((u + 0.5f) - W / 2f) / F;
                    // camera ray (cx, cy, -1) to world
                    float dx = rx * cx + ux * cy + fx, dy = ry * cx + uy * cy + fy, dz = rz * cx + uz * cy + fz;
                    int idx = v * W + u;
                    float t = Float.POSITIVE_INFINITY;
                    Box hitBox = null;
                    float hitNy = 0;
                    for (Box b : room.boxes) {
                        float tb = b.hit(x, y, z, dx, dy, dz, ny);
                        if (tb < t) { t = tb; hitBox = b; hitNy = ny[0]; }
                    }
                    // t is distance along a ray whose camera-z component is 1: that IS the depth
                    float depth = t;
                    int conf = 160 + rnd.nextInt(96);
                    if (hitBox != null && hitBox.glossy && hitNy > 0.5f && rnd.nextFloat() < 0.35f) {
                        // reflection: the ray bounces off the shiny floor; ARCore sees the mirror image
                        float hx = x + dx * t, hy = y + dy * t, hz = z + dz * t;
                        float t2 = Float.POSITIVE_INFINITY;
                        for (Box b : room.boxes) {
                            if (b == hitBox) continue;
                            float tb = b.hit(hx, hy + 1e-3f, hz, dx, -dy, dz, ny);
                            if (tb < t2) t2 = tb;
                        }
                        if (t2 < 8f) {
                            depth = t + t2;
                            conf = rnd.nextFloat() < 0.25f ? 120 + rnd.nextInt(136) : rnd.nextInt(110);
                        }
                    }
                    if (!(depth < 6f)) { fd.depth[idx] = 0; fd.confidence[idx] = 0; continue; }
                    // ARCore-like: noise grows with distance, some pixels missing or unsure
                    float sigma = noise * (0.006f + 0.012f * depth * depth);
                    depth += (float) rnd.nextGaussian() * sigma;
                    if (rnd.nextFloat() < noise * (0.03f + 0.04f * depth)) { fd.depth[idx] = 0; fd.confidence[idx] = 0; continue; }
                    if (rnd.nextFloat() < noise * 0.06f) conf = rnd.nextInt(110);
                    fd.depth[idx] = (short) Math.max(1, Math.min(65535, Math.round(depth * 1000f)));
                    fd.confidence[idx] = (byte) conf;
                }
            }
        }
    }
}
